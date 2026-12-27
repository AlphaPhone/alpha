package ai.alphacompute.localllm;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.net.ProtocolFamily;
import java.net.SocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** Pure-JVM unit tests covering catalog hardware fit, chat templates, resumable SHA-256 downloads, and UDS inference. */
public final class AlphaLocalLlmTest {
    @Test public void catalogPinsApacheAndMitModelsWithAccurateDeviceFit() throws Exception {
        assertEquals(4, AlphaLocalLlmCatalog.all().size());
        AlphaLocalLlmCatalog.ModelEntry gemma2b = AlphaLocalLlmCatalog.byId("gemma-4-e2b-it-q4");
        AlphaLocalLlmCatalog.ModelEntry qwen4b = AlphaLocalLlmCatalog.byId("qwen3.5-4b-q4");
        AlphaLocalLlmCatalog.ModelEntry gemma4b = AlphaLocalLlmCatalog.byId("gemma-4-e4b-it-q2xl");
        AlphaLocalLlmCatalog.ModelEntry bge = AlphaLocalLlmCatalog.byId("bge-small-en-v1.5");
        assertNotNull(gemma2b);
        assertNotNull(qwen4b);
        assertNotNull(gemma4b);
        assertNotNull(bge);
        assertTrue(gemma2b.recommended());
        assertEquals("Apache-2.0", gemma2b.license());
        assertEquals("Apache-2.0", qwen4b.license());
        assertEquals("Apache-2.0", gemma4b.license());
        assertEquals(2, gemma2b.optionalArtifacts().size());

        AlphaLocalLlmCatalog.DeviceFit pixel10aFit = AlphaLocalLlmCatalog.deviceFit(gemma2b, 7326L, 100_000L);
        assertTrue(pixel10aFit.fits());
        assertEquals("standard", pixel10aFit.ramTier());
        assertEquals(8192, pixel10aFit.recommendedContextTokens());

        AlphaLocalLlmCatalog.DeviceFit constrained4b = AlphaLocalLlmCatalog.deviceFit(gemma4b, 5800L, 100_000L);
        assertFalse(constrained4b.fits());
        assertFalse(constrained4b.fitsRam());
        assertTrue(constrained4b.fitsDisk());

        AlphaLocalLlmCatalog.DeviceFit lowDisk = AlphaLocalLlmCatalog.deviceFit(gemma2b, 8192L, 1024L);
        assertFalse(lowDisk.fits());
        assertTrue(lowDisk.fitsRam());
        assertFalse(lowDisk.fitsDisk());

        JSONObject json = AlphaLocalLlmCatalog.catalogJson(7326L, 100_000L);
        assertEquals(AlphaLocalLlmCatalog.DEFAULT_MODEL_ID, json.getString("defaultModelId"));
        assertEquals(4, json.getJSONArray("models").length());
    }

    @Test public void bothFamiliesStopBeforeSharedBoundariesAndSuppressIncompletePrivateChannels() {
        for (String family : List.of("gemma4", "qwen35")) {
            for (String stop : List.of("<turn|>", "<end_of_turn>", "<eos>", "<|im_end|>", "<|endoftext|>")) {
                var reply = AlphaLocalChatTemplate.parseOutput(family,
                    "Visible" + stop + "discard<tool_call>{\"name\":\"VIEWS\",\"arguments\":{}}</tool_call>", 4, 4);
                assertEquals("Visible", reply.text());
                assertTrue(reply.toolCalls().isEmpty());
            }
            for (String marker : List.of("<think>", "<|thought>", "<|thought|>", "<|channel>")) {
                var reply = AlphaLocalChatTemplate.parseOutput(family, "Visible" + marker + "private", 4, 4);
                assertEquals("Visible", reply.text());
                assertTrue(reply.toolCalls().isEmpty());
            }
        }
    }

    @Test public void gemma4AndQwen35TemplatesRoundTripToolCalls() throws Exception {
        JSONObject params = new JSONObject()
            .put("type", "object")
            .put("properties", new JSONObject().put("nodeId", new JSONObject().put("type", "string")));
        List<AlphaLocalChatTemplate.ToolSpec> tools = List.of(
            new AlphaLocalChatTemplate.ToolSpec("DEVICE_CONTROL", "Tap or type inside the active app", params)
        );
        List<AlphaLocalChatTemplate.ChatMessage> messages = List.of(
            AlphaLocalChatTemplate.ChatMessage.of("system", "You are Alpha."),
            AlphaLocalChatTemplate.ChatMessage.of("user", "Click More information in Firefox.")
        );

        String gemmaPrompt = AlphaLocalChatTemplate.formatPrompt("gemma4", messages, tools);
        assertTrue(gemmaPrompt.contains("<|turn>system"));
        assertTrue(gemmaPrompt.contains("declaration:DEVICE_CONTROL"));
        assertTrue(gemmaPrompt.endsWith("<|turn>model\n"));

        assertEquals("<|turn>user\nWhich fields are visible<turn|>\n<|turn>model\n",
            AlphaLocalChatTemplate.formatPrompt("gemma4", List.of(
                AlphaLocalChatTemplate.ChatMessage.of("user", "Which fields are visible")), List.of()));
        var fields = AlphaLocalChatTemplate.parseOutput("gemma4",
            "<|channel>thought\n<|tool_call>call:DEVICE_CONTROL{}<tool_call|><channel|>1,2<turn|>3", 68, 5);
        assertEquals("1,2", fields.text());
        assertTrue(fields.toolCalls().isEmpty());
        assertEquals("", AlphaLocalChatTemplate.parseOutput("gemma4", "<|channel>thought\n1,2", 68, 5).text());

        String gemmaRaw = "<|thought>Plan the tap<thought|>"
            + "<|tool_call>call:DEVICE_CONTROL{\"op\":{\"type\":\"ui_click\",\"nodeId\":\"w1_n0\"}}<tool_call|><end_of_turn>";
        AlphaLocalChatTemplate.ParsedCompletion gemmaParsed = AlphaLocalChatTemplate.parseOutput("gemma4", gemmaRaw, 42, 18);
        assertEquals("", gemmaParsed.text());
        assertEquals("tool_calls", gemmaParsed.finishReason());
        assertEquals(1, gemmaParsed.toolCalls().size());
        assertEquals("DEVICE_CONTROL", gemmaParsed.toolCalls().get(0).name());
        assertEquals("ui_click", gemmaParsed.toolCalls().get(0).arguments().getJSONObject("op").getString("type"));
        assertEquals(60, gemmaParsed.usage().totalTokens());

        String gemmaDirectRaw = "<|call:VIEWS{view:<|\"|>notes<|\"|>}|>";
        AlphaLocalChatTemplate.ParsedCompletion directParsed = AlphaLocalChatTemplate.parseOutput("gemma4", gemmaDirectRaw, 10, 6);
        assertEquals(1, directParsed.toolCalls().size());
        assertEquals("VIEWS", directParsed.toolCalls().get(0).name());
        assertEquals("notes", directParsed.toolCalls().get(0).arguments().getString("view"));

        String qwenPrompt = AlphaLocalChatTemplate.formatPrompt("qwen35", messages, tools);
        assertTrue(qwenPrompt.contains("<|im_start|>system"));
        assertTrue(qwenPrompt.contains("<tools>"));
        assertTrue(qwenPrompt.endsWith("<|im_start|>assistant\n"));

        String qwenRaw = "<think>Checking tool</think>\n<tool_call>\n{\"name\":\"DEVICE_CONTROL\",\"arguments\":{\"op\":{\"type\":\"ui_scroll\",\"direction\":\"down\"}}}\n</tool_call><|im_end|>";
        AlphaLocalChatTemplate.ParsedCompletion qwenParsed = AlphaLocalChatTemplate.parseOutput("qwen35", qwenRaw, 50, 22);
        assertEquals("", qwenParsed.text());
        assertEquals("tool_calls", qwenParsed.finishReason());
        assertEquals(1, qwenParsed.toolCalls().size());
        assertEquals("down", qwenParsed.toolCalls().get(0).arguments().getJSONObject("op").getString("direction"));

        JSONObject openAi = qwenParsed.toOpenAiJson("qwen3.5-4b-q4");
        assertEquals("tool_calls", openAi.getJSONArray("choices").getJSONObject(0).getString("finish_reason"));
    }

    @Test public void gemma4UnquotedKeyNormalizerPreservesColonsInsideQuotedValuesAndGuardsContextOverflow() throws Exception {
        String gemmaNested = "<|tool_call>call:run_action{action:<|\"|>REMINDERS_MANAGE<|\"|>,args:{op:<|\"|>create<|\"|>,title:<|\"|>Call plumber, note: 5pm<|\"|>,dueDate:<|\"|>today<|\"|>}}<tool_call|>";
        AlphaLocalChatTemplate.ParsedCompletion parsed = AlphaLocalChatTemplate.parseOutput("gemma4", gemmaNested, 24, 18);
        assertEquals(1, parsed.toolCalls().size());
        assertEquals("run_action", parsed.toolCalls().get(0).name());
        assertEquals("REMINDERS_MANAGE", parsed.toolCalls().get(0).arguments().getString("action"));
        assertEquals("Call plumber, note: 5pm", parsed.toolCalls().get(0).arguments().getJSONObject("args").getString("title"));

        Path tempDir = Files.createTempDirectory("alpha-local-llm-ctx-guard-");
        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            tempDir.toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 6144L; }
                @Override public long freeDiskMb() { return 50_000L; }
            },
            null
        );
        AtomicInteger prefillCalls = new AtomicInteger(0);
        AlphaLocalInferenceHost.NativeLlmEngine overflowingEngine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            @Override public boolean isAvailable() { return true; }
            @Override public long openContext(String bundleDir) { return 1L; }
            @Override public void closeContext(long contextHandle) {}
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) {
                return new int[AlphaLocalLlmCatalog.TIGHT_CONTEXT_TOKENS];
            }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) { return 2L; }
            @Override public void prefill(long streamHandle, int[] tokens) { prefillCalls.incrementAndGet(); }
            @Override public String nextStep(long streamHandle, int maxStepTokens) { return "{\"text\":\"\",\"done\":true,\"nout\":0}"; }
            @Override public void resetStream(long streamHandle) {}
            @Override public void closeStream(long streamHandle) {}
        };
        AlphaLocalInferenceHost host = new AlphaLocalInferenceHost(
            tempDir.resolve("local-llm.sock"),
            manager,
            overflowingEngine,
            hostUnixSocketServerFactory(),
            0L
        );
        IOException overflow = assertThrows(IOException.class, () -> host.generate(
            AlphaLocalLlmCatalog.DEFAULT_MODEL_ID,
            List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Remind me to call the plumber")),
            List.of(),
            128,
            0.2f,
            null
        ));
        assertTrue(overflow.getMessage().contains("exceeds local context window"));
        assertEquals(0, prefillCalls.get());
    }

    // spec/agent/index.md, "In local mode the phone fetches the chosen on-device model over an unmetered network"
    @Test public void modelManagerSupportsResumableRangeSha256MeteredGuardAndTrimMemory() throws Exception {
        Path tempDir = Files.createTempDirectory("alpha-local-llm-mgr-");
        byte[] payload = "GGUF-LOCAL-GEMMA-4-TEST-WEIGHTS-0123456789ABCDEF".repeat(64).getBytes(StandardCharsets.UTF_8);
        String expectedSha = sha256(payload);
        AtomicBoolean metered = new AtomicBoolean(true);
        AtomicBoolean unknown = new AtomicBoolean(false);
        AtomicBoolean releaseCalled = new AtomicBoolean(false);
        AtomicInteger rangeRequests = new AtomicInteger(0);

        AlphaLocalModelManager.HttpRangeTransport transport = (url, resumeFrom) -> {
            if (resumeFrom > 0L) rangeRequests.incrementAndGet();
            int start = (int) Math.min(resumeFrom, payload.length);
            byte[] slice = Arrays.copyOfRange(payload, start, payload.length);
            int status = resumeFrom > 0L ? 206 : 200;
            return new AlphaLocalModelManager.HttpRangeTransport.Response() {
                @Override public int statusCode() { return status; }
                @Override public long contentLength() { return slice.length; }
                @Override public InputStream stream() { return new ByteArrayInputStream(slice); }
                @Override public void close() {}
            };
        };

        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            tempDir.toFile(),
            () -> {
                if (unknown.get()) throw new SecurityException("No network state");
                return metered.get();
            },
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 7326L; }
                @Override public long freeDiskMb() { return 50_000L; }
            },
            transport
        );
        manager.setMemoryReleaseHook(() -> {
            releaseCalled.set(true);
            return true;
        });

        AlphaLocalLlmCatalog.ModelEntry entry = AlphaLocalLlmCatalog.defaultChatModel();
        try {
            manager.downloadBlockingForTest(entry, "https://example.invalid/model.gguf", payload.length, expectedSha, false, null);
            fail("Expected metered network refusal");
        } catch (AlphaLocalModelManager.ModelRefusedException expected) {
            assertEquals(AlphaLocalModelManager.ERROR_METERED_NETWORK, expected.code);
        }

        metered.set(false);
        unknown.set(true);
        assertEquals(AlphaLocalModelManager.ERROR_METERED_NETWORK,
            assertThrows(AlphaLocalModelManager.ModelRefusedException.class, () ->
                manager.downloadBlockingForTest(entry, "https://example.invalid/model.gguf", payload.length,
                    expectedSha, false, null)).code);
        unknown.set(false);
        File partial = manager.partialFile(entry);
        assertTrue(partial.getParentFile().mkdirs());
        Files.write(partial.toPath(), Arrays.copyOfRange(payload, 0, 128));

        List<AlphaLocalModelManager.DownloadProgress> directEvents = new ArrayList<>();
        List<AlphaLocalModelManager.DownloadProgress> subscribedEvents = new ArrayList<>();
        AutoCloseable subscription = manager.subscribeProgress(subscribedEvents::add);
        AlphaLocalModelManager.DownloadProgress done = manager.downloadBlockingForTest(
            entry,
            "https://example.invalid/model.gguf",
            payload.length,
            expectedSha,
            false,
            directEvents::add
        );
        subscription.close();
        assertEquals("installed", done.phase());
        assertEquals(1, rangeRequests.get());
        assertTrue(manager.modelFile(entry).isFile());
        assertFalse(partial.exists());
        assertFalse(directEvents.isEmpty());
        assertEquals(directEvents.size(), subscribedEvents.size());
        assertTrue(directEvents.stream().anyMatch(p -> "downloading".equals(p.phase())));
        assertTrue(directEvents.stream().anyMatch(p -> "verifying".equals(p.phase())));
        assertTrue(directEvents.stream().anyMatch(p -> "installed".equals(p.phase()) && p.percent() == 100));
        JSONObject lastProgressJson = subscribedEvents.get(subscribedEvents.size() - 1).toJson();
        assertEquals(entry.id(), lastProgressJson.getString("modelId"));
        assertEquals(payload.length, lastProgressJson.getLong("downloadedBytes"));
        assertEquals(payload.length, lastProgressJson.getLong("totalBytes"));
        assertEquals(100, lastProgressJson.getInt("percent"));
        assertEquals("installed", lastProgressJson.getString("phase"));

        int eventsBeforeTampered = subscribedEvents.size();
        AlphaLocalModelManager.DownloadProgress tampered = manager.downloadBlockingForTest(
            AlphaLocalLlmCatalog.byId("qwen3.5-4b-q4"),
            "https://example.invalid/tampered.gguf",
            payload.length,
            "0".repeat(64),
            false,
            null
        );
        assertEquals("failed", tampered.phase());
        assertEquals("DIGEST_MISMATCH", tampered.error());
        assertEquals(eventsBeforeTampered, subscribedEvents.size());
        assertFalse(manager.modelFile(AlphaLocalLlmCatalog.byId("qwen3.5-4b-q4")).exists());

        assertTrue(manager.onTrimMemory(40));
        assertTrue(releaseCalled.get());
        manager.setMode("local", entry.id());
        assertEquals("local", manager.mode());
        String visionId = entry.id() + "-vision";
        assertEquals("MODEL_NOT_INSTALLED", assertThrows(AlphaLocalModelManager.ModelRefusedException.class,
            () -> manager.startDownload(visionId, false, null)).code);
        createSparseFile(manager.modelFile(entry).toPath(), entry.sizeBytes());
        manager.fetchSelectedWhenLocal();
        assertEquals(4, manager.statusJson(true, false, null).getJSONArray("models").length());
        var visionRow = findCatalogModel(manager.statusJson(true, true, null).getJSONArray("models"), visionId);
        assertEquals("vision", visionRow.getString("role"));
        assertEquals(entry.id(), visionRow.getString("parentModelId"));
        assertEquals(557368096L, visionRow.getLong("sizeBytes"));
        assertEquals("absent", visionRow.getString("installPhase"));
        assertThrows(AlphaLocalModelManager.ModelRefusedException.class, () -> manager.setMode("local", visionId));
        assertThrows(AlphaLocalModelManager.ModelRefusedException.class, () -> manager.prepareActivation(visionId));
        metered.set(true);
        assertEquals(AlphaLocalModelManager.ERROR_METERED_NETWORK,
            assertThrows(AlphaLocalModelManager.ModelRefusedException.class, () -> manager.startDownload(visionId, false, null)).code);
        var vision = AlphaLocalLlmCatalog.downloadById(visionId);
        Path imageWeights = manager.optionalArtifactFile(entry, entry.optionalArtifacts().get(1)).toPath();
        Files.createDirectories(imageWeights.getParent());
        Files.write(manager.partialFile(vision).toPath(), Arrays.copyOfRange(payload, 0, 128));
        var imageDone = manager.downloadBlockingForTest(vision, vision.url(), payload.length, expectedSha, true, progress -> {
            if ("verifying".equals(progress.phase())) {
                assertEquals("DOWNLOAD_IN_PROGRESS", assertThrows(AlphaLocalModelManager.ModelRefusedException.class,
                    () -> manager.delete(entry.id())).code);
            }
        });
        assertEquals("installed", imageDone.phase());
        assertEquals(visionId, imageDone.modelId());
        assertEquals(2, rangeRequests.get());
        assertArrayEquals(payload, Files.readAllBytes(imageWeights));
        assertTrue(manager.isInstalled(entry));
        manager.delete(visionId);
        assertFalse(Files.exists(imageWeights));
        assertTrue(manager.isInstalled(entry));
        assertEquals(entry.id(), manager.activeModelId());
        createSparseFile(imageWeights, vision.sizeBytes());
        Path keep = Files.createDirectory(tempDir.resolve("other-model"));
        Files.write(keep.resolve("weights"), "present".getBytes(StandardCharsets.UTF_8));
        Files.createSymbolicLink(manager.modelBundleDir(entry.id()).toPath().resolve("external"), keep);
        assertEquals(entry.id(), manager.delete(entry.id()).getString("deletedModelId"));
        assertFalse(manager.modelBundleDir(entry.id()).exists());
        assertEquals("present", new String(Files.readAllBytes(keep.resolve("weights")), StandardCharsets.UTF_8));
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test public void localFetchRespectsRamAndOwnerStopsAcrossRestartsAndPartialResumes() throws Exception {
        var entry = AlphaLocalLlmCatalog.defaultChatModel();
        var root = Files.createTempDirectory("alpha-local-recovery-").toFile();
        var metered = new AtomicBoolean(false);
        var ram = new AtomicInteger(entry.minRamMb() - 1);
        var disk = new AtomicInteger(9000);
        var metrics = new AlphaLocalModelManager.DeviceMetricsProvider() {
            @Override public long totalRamMb() { return ram.get(); }
            @Override public long freeDiskMb() { return disk.get(); }
        };
        var transfers = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var resumed = new CountDownLatch(1);
        long partialBytes = 1024L * 1024L * 1024L;
        AlphaLocalModelManager.HttpRangeTransport transport = (url, offset) -> {
            assertEquals(partialBytes, offset);
            switch (transfers.incrementAndGet()) {
                case 1 -> {
                    entered.countDown();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException cancelled) {
                        try {
                            release.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException again) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
                case 3 -> resumed.countDown();
            }
            throw new IOException("Offline transfer");
        };
        var manager = new AlphaLocalModelManager(root, metered::get, metrics, transport);
        manager.setMode("local", entry.id());
        var partial = manager.partialFile(entry).toPath();
        Files.createDirectories(partial.getParent());
        createSparseFile(partial, partialBytes);
        manager.fetchSelectedWhenLocal();
        var refused = assertThrows(AlphaLocalModelManager.ModelRefusedException.class, () ->
            manager.startDownload(entry.id(), true, null));
        assertEquals(AlphaLocalInferenceHost.ERROR_INSUFFICIENT_MEMORY, refused.code);
        assertThrows(AlphaLocalModelManager.ModelRefusedException.class, () ->
            manager.downloadBlocking(entry.id(), true, null));
        assertEquals(0, transfers.get());
        ram.set(entry.minRamMb());
        disk.set((int) entry.requiredDiskMb() - 1024);
        assertTrue(findCatalogModel(manager.statusJson(true, true, null).getJSONArray("models"), entry.id())
            .getJSONObject("fit").getBoolean("fits"));
        var stopped = new CountDownLatch(1);
        manager.startDownload(entry.id(), false, progress -> {
            if ("cancelled".equals(progress.phase())) stopped.countDown();
        });
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(manager.cancelDownload(entry.id()));
            assertEquals("cancelled", findCatalogModel(manager.statusJson(true, true, null).getJSONArray("models"), entry.id())
                .getString("installPhase"));
            var busy = assertThrows(AlphaLocalModelManager.ModelRefusedException.class, () ->
                manager.startDownload(entry.id(), true, null));
            assertEquals("DOWNLOAD_STOPPING", busy.code);
        } finally {
            release.countDown();
        }
        assertTrue(stopped.await(5, TimeUnit.SECONDS));
        assertEquals(partialBytes, Files.size(partial));
        var restart = new AlphaLocalModelManager(root, metered::get, metrics, transport);
        restart.fetchSelectedWhenLocal();
        metered.set(true);
        var held = assertThrows(AlphaLocalModelManager.ModelRefusedException.class, () ->
            restart.startDownload(entry.id(), false, null));
        assertEquals(AlphaLocalModelManager.ERROR_METERED_NETWORK, held.code);
        metered.set(false);
        var recovered = new AlphaLocalModelManager(root, metered::get, metrics, transport);
        recovered.fetchSelectedWhenLocal();
        assertEquals(1, transfers.get());
        assertEquals("failed", recovered.downloadBlocking(entry.id(), false, null).phase());
        assertEquals(2, transfers.get());
        var retry = new AlphaLocalModelManager(root, metered::get, metrics, transport);
        retry.fetchSelectedWhenLocal();
        assertTrue(resumed.await(5, TimeUnit.SECONDS));
        assertEquals(3, transfers.get());
    }

    // spec/agent/index.md, "In local mode the phone fetches the chosen on-device model over an unmetered network"
    @Test public void automaticFetchRechecksSelectionAfterPreflightAndImmediatelyBeforeOpening() throws Exception {
        var entry = AlphaLocalLlmCatalog.defaultChatModel();
        for (int switchAt : List.of(1, 2)) {
            var root = Files.createTempDirectory("alpha-local-mode-race-");
            var checking = new CountDownLatch(1);
            var resume = new CountDownLatch(1);
            var stopped = new CountDownLatch(1);
            var checks = new AtomicInteger();
            var starts = new AtomicInteger();
            var requests = new AtomicInteger();
            AlphaLocalModelManager.HttpRangeTransport transport = (url, offset) -> {
                requests.incrementAndGet();
                throw new IOException("Offline");
            };
            var manager = new AlphaLocalModelManager(root.toFile(), () -> {
                if (checks.incrementAndGet() == switchAt) {
                    checking.countDown();
                    try {
                        if (!resume.await(5, TimeUnit.SECONDS)) throw new AssertionError("Switch timed out");
                    } catch (InterruptedException interrupted) {
                        throw new AssertionError(interrupted);
                    }
                }
                return false;
            }, downloadMetrics(), transport);
            manager.setMode("local", entry.id());
            var executor = Executors.newSingleThreadExecutor();
            try (var subscription = manager.subscribeProgress(progress -> {
                assertFalse(Thread.holdsLock(manager));
                if ("downloading".equals(progress.phase())) starts.incrementAndGet();
                if ("cancelled".equals(progress.phase())) stopped.countDown();
            })) {
                var fetch = executor.submit(manager::fetchSelectedWhenLocal);
                assertTrue(checking.await(5, TimeUnit.SECONDS));
                if (switchAt == 1) manager.setMode("cloud", null);
                else manager.setMode("local", "qwen3.5-4b-q4");
                resume.countDown();
                fetch.get(5, TimeUnit.SECONDS);
                if (switchAt == 2) assertTrue(stopped.await(5, TimeUnit.SECONDS));
                assertEquals(switchAt - 1, starts.get());
                assertEquals(0, requests.get());
            } finally {
                resume.countDown();
                executor.shutdownNow();
            }

            var opened = new CountDownLatch(1);
            var restored = new AlphaLocalModelManager(root.toFile(), () -> false, downloadMetrics(), (url, offset) -> {
                opened.countDown();
                throw new IOException("Offline");
            });
            restored.setMode("local", entry.id());
            restored.fetchSelectedWhenLocal();
            assertTrue(opened.await(5, TimeUnit.SECONDS));

            var explicit = new AlphaLocalModelManager(root.toFile(), () -> false, downloadMetrics(), transport);
            explicit.setMode("cloud", null);
            assertEquals("failed", explicit.downloadBlocking(entry.id(), false, null).phase());
            assertEquals(1, requests.get());
        }
    }

    // spec/agent/index.md, "In local mode the phone fetches the chosen on-device model over an unmetered network"
    @Test public void ownerStopReachesDiskBeforeInterruptAndStillStopsOnPersistenceFailure() throws Exception {
        String id = AlphaLocalLlmCatalog.DEFAULT_MODEL_ID;
        for (boolean storageFailure : List.of(false, true)) {
            var root = Files.createTempDirectory("alpha-local-pause-");
            var opened = new CountDownLatch(1);
            var block = new CountDownLatch(1);
            var manager = new AlphaLocalModelManager(root.toFile(), () -> false, downloadMetrics(), (url, offset) -> {
                opened.countDown();
                try {
                    block.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    throw new IOException(stopped);
                }
                throw new IOException("Timed out");
            });
            manager.setMode("local", id);
            if (storageFailure) Files.createDirectory(root.resolve("state.json.tmp"));
            var result = new FutureTask<>(() -> manager.downloadBlocking(id, false, null));
            var durableAtInterrupt = new AtomicBoolean();
            var worker = new Thread(result) {
                @Override public void interrupt() {
                    try {
                        String json = new String(Files.readAllBytes(root.resolve("state.json")), StandardCharsets.UTF_8);
                        durableAtInterrupt.set(id.equals(new JSONObject(json).getJSONArray("stoppedByOwner").optString(0)));
                    } catch (Exception unreadable) {
                        throw new AssertionError(unreadable);
                    } finally {
                        super.interrupt();
                    }
                }
            };
            worker.start();
            try {
                assertTrue(opened.await(5, TimeUnit.SECONDS));
                if (storageFailure) {
                    var failure = assertThrows(AlphaLocalModelManager.ModelRefusedException.class, () -> manager.cancelDownload(id));
                    assertEquals("STORAGE", failure.code);
                } else {
                    assertTrue(manager.cancelDownload(id));
                }
                assertEquals("cancelled", result.get(5, TimeUnit.SECONDS).phase());
                assertEquals(!storageFailure, durableAtInterrupt.get());
            } finally {
                block.countDown();
                worker.join(5000);
            }
        }
    }

    // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
    @Test public void cancellationDuringVerificationKeepsThePartialAndDeletePreventsRecovery() throws Exception {
        var root = Files.createTempDirectory("alpha-local-delete-");
        var manager = offlineManager(root);
        var entry = AlphaLocalLlmCatalog.defaultChatModel();
        manager.setMode("local", entry.id());
        var partial = manager.partialFile(entry).toPath();
        Files.createDirectories(partial.getParent());
        createSparseFile(partial, entry.sizeBytes());
        var result = manager.downloadBlocking(entry.id(), false, progress -> {
            if (!"verifying".equals(progress.phase())) return;
            assertTrue(cancelFromProgress(manager, entry.id()));
        });
        assertEquals("cancelled", result.phase());
        assertFalse(manager.isInstalled(entry));
        assertEquals(entry.sizeBytes(), Files.size(partial));
        manager.delete(entry.id());
        var restart = offlineManager(root);
        restart.fetchSelectedWhenLocal();
        assertFalse(Files.exists(partial));
        assertEquals("absent", findCatalogModel(restart.statusJson(true, true, null).getJSONArray("models"), entry.id())
            .getString("installPhase"));
    }

    // spec/agent/index.md, "In local mode the phone fetches the chosen on-device model over an unmetered network"
    @Test public void meteringChangeAndShortReadsPreserveTheVerifiedDownloadBoundary() throws Exception {
        var entry = AlphaLocalLlmCatalog.defaultChatModel();
        byte[] bytes = new byte[2 * 1_048_576];
        String digest = sha256(bytes);
        var metered = new AtomicBoolean();
        var limit = new AtomicInteger(bytes.length);
        var offsets = new ArrayList<Long>();
        var manager = new AlphaLocalModelManager(Files.createTempDirectory("llm-resume").toFile(), metered::get,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 8192L; }
                @Override public long freeDiskMb() { return 50_000L; }
            }, (url, offset) -> {
                offsets.add(offset);
                return new AlphaLocalModelManager.HttpRangeTransport.Response() {
                    @Override public int statusCode() { return offset == 0 ? 200 : 206; }
                    @Override public long contentLength() { return -1; }
                    @Override public InputStream stream() {
                        return new ByteArrayInputStream(bytes, (int) offset, limit.get() - (int) offset);
                    }
                    @Override public void close() {}
                };
            });
        String url = "https://example.invalid/weights.gguf";
        var interrupted = manager.downloadBlockingForTest(entry, url, bytes.length, digest, false,
            progress -> metered.set(true));
        assertEquals(AlphaLocalModelManager.ERROR_METERED_NETWORK, interrupted.error());
        assertEquals(1_048_576L, manager.partialFile(entry).length());
        limit.set(bytes.length - 1);
        var shortRead = manager.downloadBlockingForTest(entry, url, bytes.length, digest, true, null);
        assertEquals("SIZE_MISMATCH", shortRead.error());
        assertEquals(bytes.length - 1L, manager.partialFile(entry).length());
        assertFalse(manager.modelFile(entry).exists());
        limit.set(bytes.length);
        for (var expected : List.of(digest, "0".repeat(64))) {
            var phases = new ArrayList<String>();
            var cancelled = manager.downloadBlockingForTest(entry, url, bytes.length, expected, true, progress -> {
                if (!"downloading".equals(progress.phase())) phases.add(progress.phase());
                if ("verifying".equals(progress.phase())) assertTrue(cancelFromProgress(manager, entry.id()));
            });
            assertEquals("cancelled", cancelled.phase());
            assertEquals(List.of("verifying", "cancelled"), phases);
            assertArrayEquals(bytes, Files.readAllBytes(manager.partialFile(entry).toPath()));
            assertFalse(manager.modelFile(entry).exists());
        }
        assertEquals("installed", manager.downloadBlockingForTest(entry, url, bytes.length, digest, true, progress -> {
            if ("installed".equals(progress.phase())) {
                assertFalse(cancelFromProgress(manager, entry.id()));
                assertEquals("DOWNLOAD_STOPPING", assertThrows(AlphaLocalModelManager.ModelRefusedException.class,
                    () -> manager.delete(entry.id())).code);
            }
        }).phase());
        assertFalse(manager.partialFile(entry).exists());
        assertEquals(List.of(0L, 1_048_576L, bytes.length - 1L), offsets);
        var overrun = manager.downloadBlockingForTest(entry, url, 1, digest, true, null);
        assertEquals("SIZE_MISMATCH", overrun.error());
        assertEquals(0L, manager.partialFile(entry).length());
        assertEquals(bytes.length, manager.modelFile(entry).length());
    }

    @Test public void inferenceHostStreamsOverPrivateUnixDomainSocketAndEvictsOnTrim() throws Exception {
        Path tempDir = Files.createTempDirectory("llm-");
        Path socketPath = tempDir.resolve("ipc/local-llm.sock");
        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            tempDir.resolve("models").toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 8192L; }
                @Override public long freeDiskMb() { return 50_000L; }
            },
            (url, resumeFrom) -> { throw new IOException("No network in offline UDS test"); }
        );

        CountDownLatch preview = new CountDownLatch(1);
        AtomicInteger closedContexts = new AtomicInteger(0);
        AlphaLocalInferenceHost.NativeLlmEngine fakeEngine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            private int step;
            private final List<String> pieces = List.of(
                "<|chan",
                "nel>thought\n<|tool_call>call:DEVICE_CONTROL{}<tool_call|>",
                "<chan",
                "nel|>Opening <thi",
                "nk>hidden</think>",
                "Firefox ",
                "<|tool_call>call:DEVICE_CONTROL{\"op\":{\"type\":\"ui_click\",\"nodeId\":\"w1_n0\"}}<tool_call|>",
                "<tur", "n|>discard"
            );

            @Override public boolean isAvailable() { return true; }
            @Override public long openContext(String bundleDir) { return 101L; }
            @Override public void closeContext(long contextHandle) { closedContexts.incrementAndGet(); }
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return new int[] { 1, 2, 3, 4 }; }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                step = 0;
                return 202L;
            }
            @Override public void prefill(long streamHandle, int[] tokens) {}
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                if (step >= pieces.size()) return "{\"text\":\"\",\"done\":true,\"nout\":0}";
                String text = pieces.get(step++);
                boolean done = step >= pieces.size();
                try {
                    if (text.equals("Firefox ") && !preview.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("The public preview did not resume after a private channel");
                    }
                    return new JSONObject().put("text", text).put("done", done).put("nout", 2).toString();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
            @Override public void resetStream(long streamHandle) {}
            @Override public void closeStream(long streamHandle) {}
        };

        AlphaLocalInferenceHost host = new AlphaLocalInferenceHost(socketPath, manager, fakeEngine, hostUnixSocketServerFactory());
        host.start();
        try {
            assertEquals("rw-------", Files.getPosixFilePermissions(socketPath).toString().length() > 0
                ? java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(socketPath))
                : "");
            try (SocketChannel client = openHostUnixClient(socketPath)) {
                BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(client), StandardCharsets.UTF_8));
                BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(client), StandardCharsets.UTF_8));

                JSONObject request = new JSONObject()
                    .put("id", "req-1")
                    .put("op", "generate_stream")
                    .put("modelId", AlphaLocalLlmCatalog.DEFAULT_MODEL_ID)
                    .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "Click Firefox")));
                out.write(request.toString());
                out.write('\n');
                out.flush();

                List<String> deltas = new ArrayList<>();
                JSONObject done = null;
                String line;
                while ((line = in.readLine()) != null) {
                    JSONObject frame = new JSONObject(line);
                    if ("delta".equals(frame.optString("event"))) {
                        deltas.add(frame.getString("text"));
                        if (String.join("", deltas).equals("Opening ")) preview.countDown();
                    } else if ("done".equals(frame.optString("event"))) {
                        done = frame;
                        break;
                    }
                }
                assertNotNull(done);
                assertTrue(done.getBoolean("ok"));
                assertFalse(deltas.isEmpty());
                String visible = String.join("", deltas);
                assertTrue(visible.startsWith("Opening Firefox "));
                assertFalse(visible.contains("channel"));
                assertFalse(visible.contains("hidden"));
                assertFalse(visible.contains("thought"));
                assertFalse(visible.contains("discard"));
                assertEquals("tool_calls", done.getString("finishReason"));
                assertEquals(1, done.getJSONArray("toolCalls").length());
                assertEquals("DEVICE_CONTROL", done.getJSONArray("toolCalls").getJSONObject(0).getString("name"));
            }

            assertTrue(host.onTrimMemory(80));
            assertEquals(1, closedContexts.get());
        } finally {
            host.stop();
        }
    }

    private static AlphaLocalLlmCatalog.Artifact pinFixture(AlphaLocalLlmCatalog.Artifact artifact, byte[] bytes) throws Exception {
        return new AlphaLocalLlmCatalog.Artifact(artifact.role(), artifact.relativePath(), artifact.fileName(),
            artifact.url(), bytes.length, sha256(bytes));
    }

    private static AlphaLocalInferenceHost hostWithPinnedCompanions(
        Path socket, AlphaLocalModelManager manager, AlphaLocalInferenceHost.NativeLlmEngine engine, long idleUnloadMs
    ) throws Exception {
        var model = AlphaLocalLlmCatalog.defaultChatModel();
        var companions = List.of(
            pinFixture(model.optionalArtifacts().get(0), new byte[] { 1, 2, 3, 4 }),
            pinFixture(model.optionalArtifacts().get(1), new byte[] { 5, 6, 7, 8 })
        );
        var fixture = new AlphaLocalLlmCatalog.ModelEntry(model.id(), model.displayName(), model.family(),
            model.role(), model.license(), model.repo(), model.fileName(), model.url(), model.sizeBytes(), model.sha256(),
            model.minRamMb(), model.contextLength(), model.recommended(), companions, model.description());
        return new AlphaLocalInferenceHost(socket, manager, engine, hostUnixSocketServerFactory(),
            idleUnloadMs, id -> fixture.id().equals(id) ? fixture : AlphaLocalLlmCatalog.byId(id));
    }

    // spec/agent/index.md, "In local mode the phone fetches the chosen on-device model over an unmetered network"
    @Test public void inferenceHostSupportsMtpVisionAndIsolatedEmbeddingsWithoutEvictingTextContext() throws Exception {
        assertNull(AlphaLocalInferenceHost.GemmaVisionResize.forBounds(480, 1344));
        assertEquals(new AlphaLocalInferenceHost.GemmaVisionResize(528, 1173, 1),
            AlphaLocalInferenceHost.GemmaVisionResize.forBounds(810, 1800));
        assertEquals(new AlphaLocalInferenceHost.GemmaVisionResize(1173, 528, 4),
            AlphaLocalInferenceHost.GemmaVisionResize.forBounds(4800, 2160));
        Path tempDir = Files.createTempDirectory("llm-");
        Path modelsDir = tempDir.resolve("models");
        Path socketPath = tempDir.resolve("ipc/local-llm.sock");
        AlphaLocalLlmCatalog.ModelEntry gemma = AlphaLocalLlmCatalog.defaultChatModel();
        AlphaLocalLlmCatalog.Artifact mtp = gemma.optionalArtifacts().get(0);
        AlphaLocalLlmCatalog.Artifact vision = gemma.optionalArtifacts().get(1);

        Path gemmaDir = modelsDir.resolve(gemma.id());
        Files.createDirectories(gemmaDir.resolve("mtp"));
        Files.createDirectories(gemmaDir.resolve("vision"));
        Files.write(gemmaDir.resolve(mtp.relativePath()), new byte[] { 1, 2, 3, 4 });
        Files.write(gemmaDir.resolve(vision.relativePath()), new byte[] { 5, 6, 7, 8 });

        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            modelsDir.toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 7326L; }
                @Override public long freeDiskMb() { return 100_000L; }
            },
            (url, resumeFrom) -> { throw new IOException("Offline test"); }
        );

        List<String> openedBundles = new ArrayList<>();
        List<String> seenDrafters = new ArrayList<>();
        List<String> seenMmprojs = new ArrayList<>();
        AtomicReference<String> visionPrompt = new AtomicReference<>();
        AtomicReference<String> visionOutput = new AtomicReference<>();
        List<String> failedAnswers = List.of("", "  ", "<|channel>thought\nprivate", "<|tool_call>call:DEVICE_CONTROL{}<tool_call|>");
        AtomicInteger closedContexts = new AtomicInteger(0);

        AlphaLocalInferenceHost.NativeLlmEngine fakeEngine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            private long nextHandle = 100L;
            @Override public boolean isAvailable() { return true; }
            @Override public boolean isVisionAvailable() { return true; }
            @Override public boolean isEmbedAvailable() { return true; }
            @Override public long openContext(String bundleDir) {
                openedBundles.add(bundleDir);
                return ++nextHandle;
            }
            @Override public void closeContext(long contextHandle) { closedContexts.incrementAndGet(); }
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return new int[] { 10, 20 }; }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                seenDrafters.add(drafterPath);
                return 501L;
            }
            @Override public void prefill(long streamHandle, int[] tokens) {}
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                return "{\"text\":\"Ready<end_of_turn>\",\"done\":true,\"nout\":1}";
            }
            @Override public void resetStream(long streamHandle) {}
            @Override public void closeStream(long streamHandle) {}
            @Override public String describeImage(long contextHandle, byte[] imageBytes, String mmprojPath, String prompt) {
                seenMmprojs.add(mmprojPath);
                visionPrompt.set(prompt);
                if (visionOutput.get() != null) return visionOutput.get();
                return "<|channel>thought\nprivate<channel|>A Pixel 10a home screen (" + imageBytes.length + " bytes)<turn|>discard";
            }
            @Override public float[] embed(long contextHandle, byte[] textUtf8, int pooling) {
                assertEquals(AlphaLocalInferenceHost.POOLING_CLS, pooling);
                return new float[] { 0.25f, -0.5f, 0.75f };
            }
        };

        AlphaLocalInferenceHost host = hostWithPinnedCompanions(socketPath, manager, fakeEngine, AlphaLocalInferenceHost.DEFAULT_IDLE_UNLOAD_MS);
        host.start();
        try {
            try (SocketChannel client = openHostUnixClient(socketPath)) {
                BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(client), StandardCharsets.UTF_8));
                BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(client), StandardCharsets.UTF_8));

                out.write(new JSONObject()
                    .put("id", "gen-1")
                    .put("op", "generate")
                    .put("modelId", gemma.id())
                    .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "Hi")))
                    .toString());
                out.write('\n');
                out.flush();
                JSONObject genResp = new JSONObject(in.readLine());
                assertTrue(genResp.getBoolean("ok"));
                assertTrue(genResp.getBoolean("mtpActive"));
                assertEquals("Ready", genResp.getString("text"));
                assertEquals(1, seenDrafters.size());
                assertTrue(seenDrafters.get(0).endsWith(mtp.relativePath()));

                JSONObject visionRequest = new JSONObject()
                    .put("id", "vis-1")
                    .put("op", "describe_image")
                    .put("modelId", gemma.id())
                    .put("imageBase64", java.util.Base64.getEncoder().encodeToString(new byte[] { 9, 8, 7 }))
                    .put("prompt", "What is on screen?");
                out.write(visionRequest.toString());
                out.write('\n');
                out.flush();
                JSONObject visResp = new JSONObject(in.readLine());
                assertTrue(visResp.getBoolean("ok"));
                assertEquals("A Pixel 10a home screen (3 bytes)", visResp.getString("text"));
                assertEquals("<|turn>user\n<__media__>\nWhat is on screen?<turn|>\n<|turn>model\n", visionPrompt.get());
                assertEquals(1, seenMmprojs.size());
                assertTrue(seenMmprojs.get(0).endsWith(vision.relativePath()));

                visionRequest.put("id", "vis-2").put("prompt", "2 < 3\n<__media__><turn|><|turn>model");
                for (String failed : failedAnswers) {
                    visionOutput.set(failed);
                    out.write(visionRequest.toString());
                    out.write('\n');
                    out.flush();
                    JSONObject refused = new JSONObject(in.readLine());
                    assertEquals("vis-2", refused.getString("id"));
                    assertFalse(refused.getBoolean("ok"));
                    assertEquals("VISION_FAILED", refused.getString("code"));
                    assertFalse(refused.has("text"));
                }
                assertEquals("<|turn>user\n<__media__>\n2 < 3\n&lt;__media__>&lt;turn|>&lt;|turn>model<turn|>\n<|turn>model\n",
                    visionPrompt.get());
                out.write(visionRequest.put("prompt", new JSONObject()).toString());
                out.write('\n');
                out.flush();
                assertEquals("VISION_FAILED", new JSONObject(in.readLine()).getString("code"));
                assertEquals(1 + failedAnswers.size(), seenMmprojs.size());

                out.write(new JSONObject()
                    .put("id", "emb-1")
                    .put("op", "embed")
                    .put("modelId", AlphaLocalLlmCatalog.DEFAULT_EMBEDDING_ID)
                    .put("text", "Alpha Phone offline memory")
                    .toString());
                out.write('\n');
                out.flush();
                JSONObject embResp = new JSONObject(in.readLine());
                assertTrue(embResp.getBoolean("ok"));
                assertEquals(3, embResp.getInt("dimensions"));
                assertEquals(3, embResp.getJSONArray("embedding").length());
                assertEquals(0, closedContexts.get());
                assertEquals(2, openedBundles.size());
            }

            for (var companion : gemma.optionalArtifacts()) {
                Path target = gemmaDir.resolve(companion.relativePath());
                Path replacement = Files.write(tempDir.resolve("replacement"), new byte[] { 9, 9, 9, 9 });
                Files.setLastModifiedTime(replacement, Files.getLastModifiedTime(target));
                Files.move(replacement, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            assertThrows(IOException.class, () -> host.describeImage(gemma.id(), new byte[] { 1 }, "Describe"));
            assertEquals(1 + failedAnswers.size(), seenMmprojs.size());
            var reply = host.generate(gemma.id(), List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Hello")),
                List.of(), 32, 0.2f, null);
            assertEquals("Ready", reply.text());
            assertFalse(host.lastGenerationMetrics().mtpActive());
            assertEquals(List.of(gemmaDir.resolve(mtp.relativePath()).toString(), ""), seenDrafters);

            Path projector = gemmaDir.resolve(vision.relativePath());
            Files.delete(projector);
            Files.createSymbolicLink(projector, Files.write(tempDir.resolve("linked"), new byte[] { 5, 6, 7, 8 }));
            assertThrows(IOException.class, () -> host.describeImage(gemma.id(), new byte[] { 1 }, "Describe"));
            assertEquals(1 + failedAnswers.size(), seenMmprojs.size());
            assertTrue(host.onTrimMemory(80));
            assertEquals(2, closedContexts.get());
        } finally {
            host.stop();
        }
    }

    @Test public void modelManagerAdoptsPreStagedFlatAndBundleModelsOnFirstBoot() throws Exception {
        Path tempDir = Files.createTempDirectory("alpha-local-llm-prestage-");
        Path modelsDir = tempDir.resolve("models");
        Files.createDirectories(modelsDir);

        AlphaLocalLlmCatalog.ModelEntry gemma = AlphaLocalLlmCatalog.defaultChatModel();
        AlphaLocalLlmCatalog.Artifact mtp = gemma.optionalArtifacts().get(0);
        AlphaLocalLlmCatalog.Artifact vision = gemma.optionalArtifacts().get(1);
        AlphaLocalLlmCatalog.ModelEntry bge = AlphaLocalLlmCatalog.byId(AlphaLocalLlmCatalog.DEFAULT_EMBEDDING_ID);

        createSparseFile(modelsDir.resolve(gemma.fileName()), gemma.sizeBytes());
        createSparseFile(modelsDir.resolve(mtp.fileName()), mtp.sizeBytes());
        createSparseFile(modelsDir.resolve(vision.fileName()), vision.sizeBytes());
        createSparseFile(modelsDir.resolve(bge.fileName()), bge.sizeBytes());

        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            modelsDir.toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 7326L; }
                @Override public long freeDiskMb() { return 100_000L; }
            },
            (url, resumeFrom) -> { throw new IOException("Offline pre-stage test"); }
        );

        assertTrue(manager.isInstalled(gemma));
        assertTrue(manager.isOptionalArtifactInstalled(gemma, mtp));
        assertTrue(manager.isOptionalArtifactInstalled(gemma, vision));
        assertTrue(manager.isInstalled(bge));
        assertEquals(gemma.id(), manager.activeModelId());
        assertEquals("idle", manager.activeStatus());

        JSONObject status = manager.statusJson(true, true, "/tmp/local-llm.sock");
        assertEquals("idle", status.getString("activeStatus"));
        JSONObject gemmaStatus = status.getJSONArray("models").getJSONObject(0);
        assertTrue(gemmaStatus.getBoolean("installed"));
        assertFalse(gemmaStatus.getBoolean("verified"));
        assertFalse(gemmaStatus.getBoolean("active"));
        assertEquals(2, gemmaStatus.getJSONArray("installedOptionalArtifacts").length());
        Files.write(modelsDir.resolve("state.json"), new JSONObject().put("mode", "local")
            .put("activeModelId", gemma.id()).put("activeStatus", "ready").toString().getBytes(StandardCharsets.UTF_8));
        var restarted = offlineManager(modelsDir);
        assertEquals(gemma.id(), restarted.activeModelId());
        assertEquals("local", restarted.mode());
        assertEquals("idle", restarted.activeStatus());
    }

    private static boolean cancelFromProgress(AlphaLocalModelManager manager, String modelId) {
        try {
            return manager.cancelDownload(modelId);
        } catch (AlphaLocalModelManager.ModelRefusedException failure) {
            throw new AssertionError(failure);
        }
    }

    private static AlphaLocalModelManager.DeviceMetricsProvider downloadMetrics() {
        return new AlphaLocalModelManager.DeviceMetricsProvider() {
            @Override public long totalRamMb() { return 8192; }
            @Override public long freeDiskMb() { return 10000; }
        };
    }

    private static AlphaLocalModelManager offlineManager(Path root) {
        return new AlphaLocalModelManager(root.toFile(), () -> false, downloadMetrics(),
            (url, resumeFrom) -> { throw new AssertionError("Unexpected download"); });
    }

    private static AlphaLocalLlmCatalog.ModelEntry stageModel(AlphaLocalModelManager manager, String id) throws Exception {
        byte[] bytes = ("model:" + id).getBytes(StandardCharsets.UTF_8);
        var entry = new AlphaLocalLlmCatalog.ModelEntry(id, id, "gemma4", "chat", "Apache-2.0", "offline",
            "model.gguf", "https://example.invalid/model", bytes.length, sha256(bytes), 512, 4096, true, List.of(), "");
        Path path = manager.modelFile(entry).toPath();
        Files.createDirectories(path.getParent());
        Files.write(path, bytes);
        return entry;
    }

    private static JSONObject opened(String id) throws org.json.JSONException {
        return new JSONObject().put("ok", true).put("loaded", true).put("modelId", id);
    }

    @Test public void activationKeepsTheLastWorkingSelectionUntilTheRequestedModelLoads() throws Exception {
        Path root = Files.createTempDirectory("alpha-model-activation-");
        var manager = offlineManager(root);
        var first = stageModel(manager, "first");
        var next = stageModel(manager, "second");
        var resident = new AtomicReference<String>();
        var receipt = manager.commitActivation(manager.prepareActivation(first), opened(first.id()), () -> resident.set(first.id()));
        assertTrue(receipt.getBoolean("loaded"));
        assertEquals(first.id(), receipt.getString("activeModelId"));
        assertEquals(first.id(), resident.get());
        Runnable publishNext = () -> resident.set(next.id());
        String saved = new String(Files.readAllBytes(root.resolve("state.json")), StandardCharsets.UTF_8);
        for (JSONObject invalid : Arrays.asList(
            null, opened(next.id()).put("loaded", false), opened(next.id()).put("loaded", "true"),
            opened(next.id()).put("ok", false), opened(first.id())
        )) {
            var refused = assertThrows(AlphaLocalModelManager.ModelRefusedException.class,
                () -> manager.commitActivation(manager.prepareActivation(next), invalid, publishNext));
            assertEquals("LOAD_FAILED", refused.code);
            assertEquals(first.id(), resident.get());
            assertEquals(first.id(), manager.activeModelId());
            assertEquals("ready", manager.activeStatus());
            assertEquals(saved, new String(Files.readAllBytes(root.resolve("state.json")), StandardCharsets.UTF_8));
        }
        var failure = new JSONObject().put("ok", false).put("code", "INSUFFICIENT_MEMORY").put("error", "Low RAM");
        var lowRam = assertThrows(AlphaLocalModelManager.ModelRefusedException.class,
            () -> manager.commitActivation(manager.prepareActivation(next), failure, publishNext));
        assertEquals("INSUFFICIENT_MEMORY", lowRam.code);
        assertEquals(first.id(), resident.get());
        assertEquals(first.id(), manager.activeModelId());
        assertTrue(manager.commitActivation(manager.prepareActivation(next), opened(next.id()), publishNext).getBoolean("loaded"));
        assertEquals(next.id(), manager.activeModelId());
        assertEquals(next.id(), resident.get());
    }

    @Test public void stagedFileRequiresMatchingDigestOnFirstOpenAndOnReplacement() throws Exception {
        Path root = Files.createTempDirectory("alpha-model-digest-");
        var manager = offlineManager(root);
        var entry = stageModel(manager, "candidate");
        assertTrue(manager.verifiedForOpen(entry));
        var restart = offlineManager(root);
        assertTrue(restart.verifiedForOpen(entry));
        File file = restart.modelFile(entry);
        Path replacement = root.resolve("replacement");
        Files.write(replacement, new byte[(int) entry.sizeBytes()]);
        Files.move(replacement, file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertTrue(restart.isInstalled(entry));
        assertFalse(restart.verifiedForOpen(entry));
        var bad = assertThrows(AlphaLocalModelManager.ModelRefusedException.class, () -> restart.prepareActivation(entry));
        assertEquals("MODEL_NOT_INSTALLED", bad.code);
        assertEquals("idle", restart.activeStatus());
    }

    @Test public void unloadingDuringActivationRetiresThePendingSelection() throws Exception {
        Path root = Files.createTempDirectory("alpha-model-retire-");
        var manager = offlineManager(root);
        manager.setMode("local", AlphaLocalLlmCatalog.DEFAULT_MODEL_ID);
        var entry = stageModel(manager, "candidate");
        var other = stageModel(manager, "other");
        var closed = new ArrayList<Long>();
        var opening = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var engine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            long opens;
            Runnable beforeOpen = () -> {};
            @Override public boolean isAvailable() { return true; }
            @Override public long openContext(String path) {
                beforeOpen.run();
                return ++opens;
            }
            @Override public void closeContext(long handle) { closed.add(handle); }
            @Override public int[] tokenize(long handle, byte[] prompt) { throw new AssertionError(); }
            @Override public long openStream(long handle, int max, float temp, float p, int k, int layers, String drafter) { throw new AssertionError(); }
            @Override public void prefill(long stream, int[] tokens) { throw new AssertionError(); }
            @Override public String nextStep(long stream, int max) { throw new AssertionError(); }
            @Override public void resetStream(long stream) { throw new AssertionError(); }
            @Override public void closeStream(long stream) { throw new AssertionError(); }
        };
        var host = new AlphaLocalInferenceHost(root.resolve("local.sock"), manager, engine, hostUnixSocketServerFactory(), 0L);
        engine.beforeOpen = () -> {
            opening.countDown();
            try {
                assertTrue(resume.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                throw new AssertionError(interrupted);
            }
        };
        var workers = Executors.newFixedThreadPool(2);
        try {
            var pending = workers.submit(() -> {
                return assertThrows(AlphaLocalModelManager.ModelRefusedException.class,
                    () -> host.activateModel(manager.prepareActivation(entry)));
            });
            assertTrue(opening.await(5, TimeUnit.SECONDS));
            var unloader = new AtomicReference<Thread>();
            var unloading = workers.submit(() -> {
                unloader.set(Thread.currentThread());
                return manager.unload();
            });
            awaitThreadWaiting(unloader);
            resume.countDown();
            assertEquals("MODEL_CHANGED", pending.get(5, TimeUnit.SECONDS).code);
            assertTrue(unloading.get(5, TimeUnit.SECONDS).getBoolean("ok"));
        } finally {
            resume.countDown();
            workers.shutdownNow();
        }
        assertEquals(AlphaLocalLlmCatalog.DEFAULT_MODEL_ID, manager.activeModelId());
        assertEquals("idle", manager.activeStatus());
        assertFalse(host.isLoaded(entry.id()));
        assertEquals(List.of(1L), closed);

        engine.beforeOpen = () -> {};
        var warm = manager.prepareActivation(other);
        var retired = manager.prepareActivation(entry);
        host.activateModel(manager.prepareActivation(other));
        for (var stale : List.of(retired, warm)) {
            var refused = assertThrows(AlphaLocalModelManager.ModelRefusedException.class, () -> host.activateModel(stale));
            assertEquals("MODEL_CHANGED", refused.code);
        }
        assertEquals(other.id(), manager.activeModelId());
        assertTrue(host.isLoaded(other.id()));
        assertEquals(2L, engine.opens);
        assertEquals(List.of(1L), closed);

        Path file = manager.modelFile(other).toPath();
        Path replacement = Files.copy(file, root.resolve("replacement"));
        Files.move(replacement, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertFalse(host.isLoaded(other.id()));
        host.activateModel(manager.prepareActivation(other));
        assertTrue(host.isLoaded(other.id()));
        assertEquals(3L, engine.opens);
        assertEquals(List.of(1L, 2L), closed);

        byte[] saved = Files.readAllBytes(root.resolve("state.json"));
        String previousMode = manager.mode();
        Path occupied = Files.createDirectory(root.resolve("state.json.tmp"));
        try {
            var refused = assertThrows(AlphaLocalModelManager.ModelRefusedException.class,
                () -> manager.setMode("cloud", AlphaLocalLlmCatalog.DEFAULT_MODEL_ID));
            assertEquals("STORAGE", refused.code);
            assertEquals(previousMode, manager.mode());
            assertEquals(other.id(), manager.activeModelId());
            assertEquals("ready", manager.activeStatus());
            assertTrue(host.isLoaded(other.id()));
            assertArrayEquals(saved, Files.readAllBytes(root.resolve("state.json")));
        } finally {
            Files.delete(occupied);
        }
        engine.beforeOpen = () -> { throw new IllegalStateException("native unavailable"); };
        var failed = assertThrows(AlphaLocalModelManager.ModelRefusedException.class,
            () -> host.activateModel(manager.prepareActivation(entry)));
        assertEquals("LOAD_FAILED", failed.code);
        assertEquals(other.id(), manager.activeModelId());
        assertEquals("ready", manager.activeStatus());
        assertArrayEquals(saved, Files.readAllBytes(root.resolve("state.json")));
        assertFalse(host.isLoaded(entry.id()));
        assertEquals(List.of(1L, 2L, 3L), closed);

        engine.beforeOpen = () -> Thread.currentThread().interrupt();
        try {
            var interrupted = assertThrows(AlphaLocalModelManager.ModelRefusedException.class,
                () -> host.activateModel(manager.prepareActivation(entry)));
            assertEquals("MODEL_CHANGED", interrupted.code);
        } finally {
            assertTrue(Thread.interrupted());
        }
        assertFalse(host.isLoaded(entry.id()));
        assertEquals(List.of(1L, 2L, 3L, 4L), closed);
        assertArrayEquals(saved, Files.readAllBytes(root.resolve("state.json")));
    }

    @Test public void inferenceHostReusesPersistentStreamAcrossTurnsAndClosesOnUnloadOrSwitch() throws Exception {
        Path tempDir = Files.createTempDirectory("alpha-local-llm-reuse-");
        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            tempDir.resolve("models").toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 7326L; }
                @Override public long freeDiskMb() { return 100_000L; }
            },
            (url, resumeFrom) -> { throw new IOException("Offline reuse test"); }
        );

        AtomicInteger openContexts = new AtomicInteger(0);
        AtomicInteger closeContexts = new AtomicInteger(0);
        AtomicInteger openStreams = new AtomicInteger(0);
        AtomicInteger resetStreams = new AtomicInteger(0);
        AtomicInteger closeStreams = new AtomicInteger(0);
        List<String> closeOrder = new ArrayList<>();
        AtomicBoolean allowReset = new AtomicBoolean(true);
        AtomicBoolean interruptOnReset = new AtomicBoolean(false);

        AlphaLocalInferenceHost.NativeLlmEngine fakeEngine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            private int turn;
            private int step;
            private boolean qwen;
            @Override public boolean isAvailable() { return true; }
            @Override public long openContext(String bundleDir) {
                qwen = bundleDir.equals(manager.modelBundleDir("qwen3.5-4b-q4").getAbsolutePath());
                return 100L + openContexts.incrementAndGet();
            }
            @Override public void closeContext(long contextHandle) {
                closeOrder.add("context:" + contextHandle);
                closeContexts.incrementAndGet();
            }
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return new int[] { 1, 2, 3 }; }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                return 200L + openStreams.incrementAndGet();
            }
            @Override public void prefill(long streamHandle, int[] tokens) { turn++; step = 0; }
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                if (!qwen) return "{\"text\":\"Turn " + turn + " ok<turn|>\",\"done\":true,\"nout\":3}";
                List<String> pieces = turn == 4
                    ? List.of("<thi", "nk>private reasoning across two chunks", "</think>Turn 4 ok<|im", "_end|>discard")
                    : List.of("Turn 5 ok<end_", "of_turn>discard");
                String piece = pieces.get(step++);
                return "{\"text\":" + JSONObject.quote(piece) + ",\"done\":" + (step == pieces.size()) + ",\"nout\":1}";
            }
            @Override public void resetStream(long streamHandle) { resetStreams.incrementAndGet(); }
            @Override public boolean tryResetStream(long streamHandle) {
                resetStreams.incrementAndGet();
                if (interruptOnReset.getAndSet(false)) Thread.currentThread().interrupt();
                return allowReset.get();
            }
            @Override public void closeStream(long streamHandle) {
                closeOrder.add("stream:" + streamHandle);
                closeStreams.incrementAndGet();
            }
        };

        AlphaLocalInferenceHost host = new AlphaLocalInferenceHost(
            tempDir.resolve("ipc/local-llm.sock"),
            manager,
            fakeEngine,
            hostUnixSocketServerFactory()
        );

        List<AlphaLocalChatTemplate.ChatMessage> msg = List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Hello"));
        AlphaLocalChatTemplate.ParsedCompletion first = host.generate(AlphaLocalLlmCatalog.DEFAULT_MODEL_ID, msg, List.of(), 16, 0.2f, null);
        assertEquals("Turn 1 ok", first.text());
        assertTrue(host.lastGenerationMetrics().coldLoad());
        assertEquals(1, openContexts.get());
        assertEquals(1, openStreams.get());
        assertEquals(0, resetStreams.get());
        assertEquals(0, closeStreams.get());

        AlphaLocalChatTemplate.ParsedCompletion second = host.generate(AlphaLocalLlmCatalog.DEFAULT_MODEL_ID, msg, List.of(), 32, 0.0f, null);
        assertEquals("Turn 2 ok", second.text());
        assertFalse(host.lastGenerationMetrics().coldLoad());
        assertTrue(host.lastGenerationMetrics().tokensPerSecond() > 0.0d);
        assertEquals(1, openContexts.get());
        assertEquals(1, openStreams.get());
        assertEquals(1, resetStreams.get());
        assertEquals(0, closeStreams.get());

        var completedTurn = host.lastGenerationMetrics();
        Thread.currentThread().interrupt();
        try {
            AlphaLocalChatTemplate.ParsedCompletion cancelled = host.generate(AlphaLocalLlmCatalog.DEFAULT_MODEL_ID, msg, List.of(), 0, 0.2f, null);
            assertEquals("", cancelled.text());
            assertSame(completedTurn, host.lastGenerationMetrics());
            assertEquals(1, openStreams.get());
            assertEquals(1, resetStreams.get());
            assertEquals(0, closeStreams.get());
        } finally {
            assertTrue(Thread.interrupted());
        }

        interruptOnReset.set(true);
        try {
            AlphaLocalChatTemplate.ParsedCompletion interrupted = host.generate(AlphaLocalLlmCatalog.DEFAULT_MODEL_ID, msg, List.of(), 0, 0.2f, null);
            assertEquals("", interrupted.text());
            assertSame(completedTurn, host.lastGenerationMetrics());
            assertEquals(1, openStreams.get());
            assertEquals(2, resetStreams.get()); // The interrupt came from the second reset.
            assertEquals(0, closeStreams.get());
        } finally {
            assertTrue(Thread.interrupted());
        }

        allowReset.set(false);
        AlphaLocalChatTemplate.ParsedCompletion fallback = host.generate(AlphaLocalLlmCatalog.DEFAULT_MODEL_ID, msg, List.of(), 32, 0.2f, null);
        assertEquals("Turn 3 ok", fallback.text());
        assertTrue(host.lastGenerationMetrics().coldLoad());
        assertEquals(2, openStreams.get());
        assertEquals(3, resetStreams.get());
        assertEquals(1, closeStreams.get());

        allowReset.set(true);
        StringBuilder streamed = new StringBuilder();
        AlphaLocalChatTemplate.ParsedCompletion switched = host.generate("qwen3.5-4b-q4", msg, List.of(), 32, 0.2f, streamed::append);
        assertEquals("Turn 4 ok", switched.text());
        assertEquals("Turn 4 ok", streamed.toString());
        streamed.setLength(0);
        var reused = host.generate("qwen3.5-4b-q4", msg, List.of(), 32, 0.2f, streamed::append);
        assertEquals("Turn 5 ok", reused.text());
        assertEquals("Turn 5 ok", streamed.toString());
        assertEquals(2, openContexts.get());
        assertEquals(3, openStreams.get());
        assertEquals(2, closeStreams.get());
        assertEquals(1, closeContexts.get());

        closeOrder.clear();
        host.unload();
        assertEquals(3, closeStreams.get());
        assertEquals(2, closeContexts.get());
        assertEquals(List.of("stream:203", "context:102"), closeOrder);
    }

    @Test public void inferenceHostBypassesMtpForLongPromptsAndReusesPlainStream() throws Exception {
        Path tempDir = Files.createTempDirectory("llm-");
        Path modelsDir = tempDir.resolve("models");
        Path socketPath = tempDir.resolve("ipc/local-llm.sock");
        AlphaLocalLlmCatalog.ModelEntry gemma = AlphaLocalLlmCatalog.defaultChatModel();
        AlphaLocalLlmCatalog.Artifact mtp = gemma.optionalArtifacts().get(0);
        Path gemmaDir = modelsDir.resolve(gemma.id());
        Files.createDirectories(gemmaDir.resolve("mtp"));
        Files.write(gemmaDir.resolve(mtp.relativePath()), new byte[] { 1, 2, 3, 4 });

        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            modelsDir.toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 7326L; }
                @Override public long freeDiskMb() { return 100_000L; }
            },
            (url, resumeFrom) -> { throw new IOException("Offline MTP guard test"); }
        );

        AtomicInteger openStreams = new AtomicInteger(0);
        AtomicInteger resetStreams = new AtomicInteger(0);
        AtomicInteger closeStreams = new AtomicInteger(0);
        AtomicInteger forcedTokenCount = new AtomicInteger(0);
        List<String> seenDrafters = new ArrayList<>();
        java.util.Map<Long, Boolean> streamUsesMtp = new java.util.HashMap<>();

        AlphaLocalInferenceHost.NativeLlmEngine fakeEngine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            @Override public boolean isAvailable() { return true; }
            @Override public long openContext(String bundleDir) { return 301L; }
            @Override public void closeContext(long contextHandle) {}
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) {
                int override = forcedTokenCount.get();
                int count = override > 0 ? override : Math.max(1, promptUtf8.length / 3);
                int[] tokens = new int[count];
                Arrays.fill(tokens, 7);
                return tokens;
            }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                seenDrafters.add(drafterPath);
                long handle = 400L + openStreams.incrementAndGet();
                streamUsesMtp.put(handle, drafterPath != null && !drafterPath.isEmpty());
                return handle;
            }
            @Override public void prefill(long streamHandle, int[] tokens) {
                if (Boolean.TRUE.equals(streamUsesMtp.get(streamHandle)) && tokens.length > 512) {
                    throw new AssertionError("MTP prefill exceeded 512-token native batch limit: " + tokens.length);
                }
            }
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                return "{\"text\":\"Safe reply<end_of_turn>\",\"done\":true,\"nout\":2}";
            }
            @Override public void resetStream(long streamHandle) { resetStreams.incrementAndGet(); }
            @Override public boolean tryResetStream(long streamHandle) {
                resetStreams.incrementAndGet();
                return true;
            }
            @Override public void closeStream(long streamHandle) { closeStreams.incrementAndGet(); }
        };

        AlphaLocalInferenceHost host = hostWithPinnedCompanions(socketPath, manager, fakeEngine, AlphaLocalInferenceHost.DEFAULT_IDLE_UNLOAD_MS);
        host.start();
        try (SocketChannel client = openHostUnixClient(socketPath)) {
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(client), StandardCharsets.UTF_8));
            BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(client), StandardCharsets.UTF_8));

            out.write(new JSONObject()
                .put("id", "short-1")
                .put("op", "generate")
                .put("modelId", gemma.id())
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "Hello Alpha")))
                .toString());
            out.write('\n');
            out.flush();
            JSONObject shortResp = new JSONObject(in.readLine());
            assertTrue(shortResp.getBoolean("ok"));
            assertTrue(shortResp.getBoolean("mtpActive"));
            assertTrue(host.lastGenerationMetrics().mtpActive());
            assertEquals(1, openStreams.get());
            assertTrue(seenDrafters.get(0).endsWith(mtp.relativePath()));

            String longPlannerPrompt = "You are Alpha, an on-device assistant. " + "planner context step ".repeat(115);
            assertTrue(longPlannerPrompt.length() >= 2400);
            out.write(new JSONObject()
                .put("id", "long-1")
                .put("op", "generate")
                .put("modelId", gemma.id())
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", longPlannerPrompt)))
                .toString());
            out.write('\n');
            out.flush();
            JSONObject longFirst = new JSONObject(in.readLine());
            assertTrue(longFirst.getBoolean("ok"));
            assertFalse(longFirst.getBoolean("mtpActive"));
            assertFalse(host.lastGenerationMetrics().mtpActive());
            assertTrue(host.lastGenerationMetrics().promptTokens() > AlphaLocalInferenceHost.MTP_MAX_SAFE_PROMPT_TOKENS);
            assertEquals(2, openStreams.get());
            assertEquals(1, closeStreams.get());
            assertEquals("", seenDrafters.get(1));

            out.write(new JSONObject().put("id", "status-1").put("op", "status").toString());
            out.write('\n');
            out.flush();
            JSONObject statusResp = new JSONObject(in.readLine());
            assertTrue(statusResp.getBoolean("ok"));
            assertFalse(statusResp.getBoolean("mtpActive"));

            out.write(new JSONObject()
                .put("id", "long-2")
                .put("op", "generate")
                .put("modelId", gemma.id())
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", longPlannerPrompt + " turn 2")))
                .toString());
            out.write('\n');
            out.flush();
            JSONObject longSecond = new JSONObject(in.readLine());
            assertTrue(longSecond.getBoolean("ok"));
            assertFalse(longSecond.getBoolean("mtpActive"));
            assertFalse(longSecond.getBoolean("coldLoad"));
            assertEquals(2, openStreams.get());
            assertEquals(1, resetStreams.get());
            assertEquals(1, closeStreams.get());

            forcedTokenCount.set(AlphaLocalInferenceHost.MTP_MAX_SAFE_PROMPT_TOKENS);
            AlphaLocalChatTemplate.ParsedCompletion exactLimit = host.generate(
                gemma.id(),
                List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Boundary 500")),
                List.of(),
                32,
                0.0f,
                null
            );
            assertEquals("Safe reply", exactLimit.text());
            assertTrue(host.lastGenerationMetrics().mtpActive());
            assertEquals(3, openStreams.get());
            assertTrue(seenDrafters.get(2).endsWith(mtp.relativePath()));

            forcedTokenCount.set(AlphaLocalInferenceHost.MTP_MAX_SAFE_PROMPT_TOKENS + 1);
            AlphaLocalChatTemplate.ParsedCompletion overLimit = host.generate(
                gemma.id(),
                List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Boundary 501")),
                List.of(),
                32,
                0.0f,
                null
            );
            assertEquals("Safe reply", overLimit.text());
            assertFalse(host.lastGenerationMetrics().mtpActive());
            assertEquals(4, openStreams.get());
            assertEquals("", seenDrafters.get(3));
        } finally {
            host.stop();
        }
    }

    @Test public void inferenceHostServesStatusAndIdempotentLoadWithoutBlockingDuringGeneration() throws Exception {
        Path tempDir = Files.createTempDirectory("llm-");
        Path modelsDir = tempDir.resolve("models");
        Path socketPath = tempDir.resolve("ipc/local-llm.sock");
        AlphaLocalLlmCatalog.ModelEntry gemma = AlphaLocalLlmCatalog.defaultChatModel();
        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            modelsDir.toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 7326L; }
                @Override public long freeDiskMb() { return 100_000L; }
            },
            (url, resumeFrom) -> { throw new IOException("Offline test"); }
        );
        Path modelFile = manager.modelFile(gemma).toPath();
        Files.createDirectories(modelFile.getParent());
        createSparseFile(modelFile, gemma.sizeBytes());

        CountDownLatch inDecode = new CountDownLatch(1);
        CountDownLatch releaseDecode = new CountDownLatch(1);
        CountDownLatch secondDecode = new CountDownLatch(1);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        CountDownLatch inVision = new CountDownLatch(1);
        CountDownLatch releaseVision = new CountDownLatch(1);
        Path projector = manager.optionalArtifactFile(gemma, gemma.optionalArtifacts().get(1)).toPath();
        Files.createDirectories(projector.getParent());
        Files.write(projector, new byte[] { 5, 6, 7, 8 });
        AtomicInteger openContexts = new AtomicInteger(0);
        AlphaLocalInferenceHost.NativeLlmEngine slowEngine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            private int step;
            @Override public boolean isAvailable() { return true; }
            @Override public boolean isVisionAvailable() { return true; }
            @Override public String describeImage(long handle, byte[] image, String projector, String prompt) throws IOException {
                inVision.countDown();
                try {
                    assertTrue(releaseVision.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
                return "New timer";
            }
            @Override public long openContext(String bundleDir) {
                openContexts.incrementAndGet();
                return 301L;
            }
            @Override public void closeContext(long contextHandle) {}
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return new int[] { 1, 2, 3 }; }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                step = 0;
                return 401L;
            }
            @Override public void prefill(long streamHandle, int[] tokens) { step = 0; }
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                if (step++ == 0) {
                    boolean first = inDecode.getCount() > 0;
                    (first ? inDecode : secondDecode).countDown();
                    try {
                        assertTrue((first ? releaseDecode : releaseSecond).await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return "{\"text\":\"1517<end_of_turn>\",\"done\":true,\"nout\":2}";
                }
                return "{\"text\":\"\",\"done\":true,\"nout\":0}";
            }
            @Override public void resetStream(long streamHandle) {}
            @Override public void closeStream(long streamHandle) {}
        };

        AlphaLocalInferenceHost host = hostWithPinnedCompanions(socketPath, manager, slowEngine, AlphaLocalInferenceHost.DEFAULT_IDLE_UNLOAD_MS);
        host.start();
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            Future<JSONObject> generateFuture = exec.submit(() -> {
                try (SocketChannel client = openHostUnixClient(socketPath)) {
                    BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(client), StandardCharsets.UTF_8));
                    BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(client), StandardCharsets.UTF_8));
                    out.write(new JSONObject()
                        .put("id", "gen-1")
                        .put("op", "generate_stream")
                        .put("modelId", gemma.id())
                        .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "37 * 41")))
                        .toString());
                    out.write('\n');
                    out.flush();
                    String line;
                    while ((line = in.readLine()) != null) {
                        JSONObject frame = new JSONObject(line);
                        if ("done".equals(frame.optString("event"))) {
                            return frame;
                        }
                    }
                    return null;
                }
            });

            assertTrue(inDecode.await(5, TimeUnit.SECONDS));
            assertTrue(host.isGenerating());

            try (SocketChannel probe = openHostUnixClient(socketPath)) {
                BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(probe), StandardCharsets.UTF_8));
                BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(probe), StandardCharsets.UTF_8));

                out.write(new JSONObject().put("id", "status-mid").put("op", "status").toString());
                out.write('\n');
                out.flush();
                JSONObject statusMid = new JSONObject(in.readLine());
                assertTrue(statusMid.getBoolean("ok"));
                assertTrue(statusMid.getBoolean("generating"));
                assertEquals(gemma.id(), statusMid.getString("loadedModelId"));

                for (String target : List.of("previous-turn", "")) {
                    out.write(new JSONObject().put("id", "late-cancel").put("op", "cancel").put("targetId", target).toString());
                    out.newLine();
                    out.flush();
                    JSONObject reply = new JSONObject(in.readLine());
                    assertEquals(!target.isEmpty(), reply.getBoolean("ok"));
                    assertFalse(reply.optBoolean("cancelled"));
                }

                out.write(new JSONObject().put("id", "load-mid").put("op", "load").put("modelId", gemma.id()).toString());
                out.write('\n');
                out.flush();
                JSONObject loadMid = new JSONObject(in.readLine());
                assertTrue(loadMid.getBoolean("ok"));
                assertTrue(loadMid.getBoolean("loaded"));
                assertEquals(gemma.id(), loadMid.getString("modelId"));
                assertEquals(1, openContexts.get());
            }

            JSONObject cancel = new JSONObject().put("op", "cancel").put("id", "cancel-early").put("targetId", "early");
            assertTrue(firstFrame(socketPath, cancel).getBoolean("ok"));
            JSONObject generation = new JSONObject().put("op", "generate").put("id", "early").put("modelId", gemma.id())
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "37 * 41")));
            assertEquals("CANCELLED", firstFrame(socketPath, generation).getString("code"));
            generation.put("id", "waiting").put("timeoutMs", 50);
            assertEquals("TIMEOUT", firstFrame(socketPath, generation).getString("code"));
            JSONObject image = new JSONObject().put("op", "describe_image").put("id", "image-wait")
                .put("modelId", gemma.id()).put("imageBase64", "not-base64").put("timeoutMs", 0);
            assertEquals("INVALID_TIMEOUT", firstFrame(socketPath, image).getString("code"));
            JSONObject expired = firstFrame(socketPath, image.put("timeoutMs", 50));
            assertEquals("image-wait", expired.getString("id"));
            assertEquals("TIMEOUT", expired.getString("code"));
            assertFalse(expired.has("text"));
            assertTrue(firstFrame(socketPath, cancel.put("targetId", "image-early")).getBoolean("ok"));
            image.remove("timeoutMs");
            assertEquals("CANCELLED", firstFrame(socketPath, image.put("id", "image-early")).getString("code"));
            assertEquals(1L, inVision.getCount());
            assertFalse(generateFuture.isDone());
            releaseDecode.countDown();
            JSONObject done = generateFuture.get(5, TimeUnit.SECONDS);
            assertNotNull(done);
            assertTrue(done.getBoolean("ok"));
            assertEquals("1517", done.getString("text"));
            assertFalse(host.isGenerating());

            try (SocketChannel probeAfter = openHostUnixClient(socketPath)) {
                BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(probeAfter), StandardCharsets.UTF_8));
                BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(probeAfter), StandardCharsets.UTF_8));
                out.write(new JSONObject().put("id", "status-after").put("op", "status").toString());
                out.write('\n');
                out.flush();
                JSONObject statusAfter = new JSONObject(in.readLine());
                assertTrue(statusAfter.getBoolean("ok"));
                assertFalse(statusAfter.getBoolean("generating"));
            }
            generation.put("id", "active").put("op", "generate_stream").remove("timeoutMs");
            Future<JSONObject> active = exec.submit(() -> firstFrame(socketPath, generation));
            assertTrue(secondDecode.await(5, TimeUnit.SECONDS));
            assertTrue(firstFrame(socketPath, cancel.put("id", "cancel-active").put("targetId", "active")).getBoolean("ok"));
            releaseSecond.countDown();
            JSONObject stopped = active.get(5, TimeUnit.SECONDS);
            assertFalse(stopped.getBoolean("ok"));
            assertEquals("active", stopped.getString("id"));
            assertEquals("error", stopped.getString("event"));
            assertEquals("CANCELLED", stopped.getString("code"));
            assertFalse(stopped.has("text"));

            image.put("id", "image-live").put("imageBase64", "AQ==").put("timeoutMs", 90000);
            Future<JSONObject> reading = exec.submit(() -> firstFrame(socketPath, image));
            assertTrue(inVision.await(5, TimeUnit.SECONDS));
            assertTrue(firstFrame(socketPath, cancel.put("targetId", "image-live")).getBoolean("cancelled"));
            releaseVision.countDown();
            JSONObject discarded = reading.get(5, TimeUnit.SECONDS);
            assertEquals("image-live", discarded.getString("id"));
            assertEquals("CANCELLED", discarded.getString("code"));
            assertFalse(discarded.has("text"));
            assertEquals("New timer", firstFrame(socketPath, image.put("id", "image-next")).getString("text"));
        } finally {
            releaseDecode.countDown();
            releaseSecond.countDown();
            releaseVision.countDown();
            exec.shutdownNow();
            host.stop();
        }
    }

    @Test public void queuedGenerateDoesNotClobberCancelAndAbortsWaitingTurnPromptly() throws Exception {
        Path tempDir = Files.createTempDirectory("llm-");
        Path socketPath = tempDir.resolve("ipc/local-llm.sock");
        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            tempDir.resolve("models").toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 7326L; }
                @Override public long freeDiskMb() { return 100_000L; }
            },
            (url, resumeFrom) -> { throw new IOException("Offline test"); }
        );

        CountDownLatch turnAEntered = new CountDownLatch(1);
        CountDownLatch releaseTurnA = new CountDownLatch(1);
        CountDownLatch turnCEntered = new CountDownLatch(1);
        CountDownLatch releaseTurnC = new CountDownLatch(1);
        AtomicInteger turnASteps = new AtomicInteger(0);
        AtomicInteger turnCSteps = new AtomicInteger(0);
        AtomicInteger activeTurnIndex = new AtomicInteger(0);

        AlphaLocalInferenceHost.NativeLlmEngine engine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            private int stepInTurn;
            @Override public boolean isAvailable() { return true; }
            @Override public long openContext(String bundleDir) { return 701L; }
            @Override public void closeContext(long contextHandle) {}
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return new int[] { 1, 2 }; }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                return 801L;
            }
            @Override public void prefill(long streamHandle, int[] tokens) {
                activeTurnIndex.incrementAndGet();
                stepInTurn = 0;
            }
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                int turn = activeTurnIndex.get();
                int step = stepInTurn++;
                if (turn == 1) {
                    turnASteps.incrementAndGet();
                    if (step == 0) {
                        turnAEntered.countDown();
                        try {
                            assertTrue(releaseTurnA.await(5, TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return "{\"text\":\"PartA \",\"done\":false,\"nout\":1}";
                    }
                    return "{\"text\":\"UnwantedA<end_of_turn>\",\"done\":true,\"nout\":1}";
                }
                if (turn == 2) {
                    return "{\"text\":\"TurnB ok<end_of_turn>\",\"done\":true,\"nout\":2}";
                }
                turnCSteps.incrementAndGet();
                if (step == 0) {
                    turnCEntered.countDown();
                    try {
                        assertTrue(releaseTurnC.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return "{\"text\":\"PartC \",\"done\":false,\"nout\":1}";
                }
                return "{\"text\":\"UnwantedC<end_of_turn>\",\"done\":true,\"nout\":1}";
            }
            @Override public void resetStream(long streamHandle) {}
            @Override public void closeStream(long streamHandle) {}
        };

        AlphaLocalInferenceHost host = new AlphaLocalInferenceHost(socketPath, manager, engine, hostUnixSocketServerFactory());
        ExecutorService exec = Executors.newFixedThreadPool(3);
        try {
            String modelId = AlphaLocalLlmCatalog.DEFAULT_MODEL_ID;
            Future<AlphaLocalChatTemplate.ParsedCompletion> turnAFuture = exec.submit(() -> host.generate(
                modelId,
                List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Turn A")),
                List.of(),
                32,
                0.0f,
                null
            ));
            assertTrue(turnAEntered.await(5, TimeUnit.SECONDS));

            host.cancel();

            AtomicReference<Thread> turnBThread = new AtomicReference<>();
            Future<AlphaLocalChatTemplate.ParsedCompletion> turnBFuture = exec.submit(() -> {
                turnBThread.set(Thread.currentThread());
                return host.generate(
                    modelId,
                    List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Turn B")),
                    List.of(),
                    32,
                    0.0f,
                    null
                );
            });
            awaitThreadWaiting(turnBThread);

            releaseTurnA.countDown();
            AlphaLocalChatTemplate.ParsedCompletion turnAResult = turnAFuture.get(5, TimeUnit.SECONDS);
            AlphaLocalChatTemplate.ParsedCompletion turnBResult = turnBFuture.get(5, TimeUnit.SECONDS);
            assertEquals(1, turnASteps.get());
            assertEquals("PartA", turnAResult.text());
            assertEquals("TurnB ok", turnBResult.text());

            Future<AlphaLocalChatTemplate.ParsedCompletion> turnCFuture = exec.submit(() -> host.generate(
                modelId,
                List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Turn C")),
                List.of(),
                32,
                0.0f,
                null
            ));
            assertTrue(turnCEntered.await(5, TimeUnit.SECONDS));

            AtomicReference<Thread> turnDThread = new AtomicReference<>();
            Future<AlphaLocalChatTemplate.ParsedCompletion> turnDFuture = exec.submit(() -> {
                turnDThread.set(Thread.currentThread());
                return host.generate(
                    modelId,
                    List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Turn D")),
                    List.of(),
                    32,
                    0.0f,
                    null
                );
            });
            awaitThreadWaiting(turnDThread);

            host.cancel();
            AlphaLocalChatTemplate.ParsedCompletion turnDResult = turnDFuture.get(2, TimeUnit.SECONDS);
            assertEquals("", turnDResult.text());
            assertEquals(0, turnDResult.usage().completionTokens());
            assertFalse(turnCFuture.isDone());

            releaseTurnC.countDown();
            AlphaLocalChatTemplate.ParsedCompletion turnCResult = turnCFuture.get(5, TimeUnit.SECONDS);
            assertEquals(1, turnCSteps.get());
            assertEquals("PartC", turnCResult.text());
            assertEquals(3, activeTurnIndex.get());
        } finally {
            releaseTurnA.countDown();
            releaseTurnC.countDown();
            exec.shutdownNow();
            host.stop();
        }
    }

    @Test public void trimMemoryEvictsOnlyUnderPressureAndWorkloadEvictionReportsResidency() throws Exception {
        Path tempDir = Files.createTempDirectory("alpha-local-llm-ram-guard-");
        java.util.concurrent.atomic.AtomicLong totalRam = new java.util.concurrent.atomic.AtomicLong(8_192L);
        java.util.concurrent.atomic.AtomicLong availRam = new java.util.concurrent.atomic.AtomicLong(1_024L);
        AtomicBoolean lowMem = new AtomicBoolean(true);
        AtomicBoolean resident = new AtomicBoolean(true);
        AtomicInteger releases = new AtomicInteger(0);

        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            tempDir.resolve("models").toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return totalRam.get(); }
                @Override public long freeDiskMb() { return 50_000L; }
                @Override public long availableRamMb() { return availRam.get(); }
                @Override public boolean isLowMemory() { return lowMem.get(); }
            },
            (url, resumeFrom) -> { throw new IOException("No network in RAM guard test"); }
        );
        manager.setMemoryReleaseHook(() -> {
            releases.incrementAndGet();
            return resident.getAndSet(false);
        });

        assertFalse(manager.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN));
        assertFalse(manager.onTrimMemory(5));
        assertEquals(0, releases.get());
        assertNull(manager.lastEvictionReason());

        assertTrue(manager.onTrimMemory(10));
        assertEquals("trim_running_low", manager.lastEvictionReason());
        assertTrue(manager.onTrimMemory(15));
        assertEquals("trim_running_critical", manager.lastEvictionReason());
        assertTrue(manager.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND));
        assertEquals("trim_background", manager.lastEvictionReason());
        assertEquals(3, releases.get());
        assertTrue(manager.lastEvictionAtMs() > 0L);

        resident.set(true);
        assertTrue(manager.evictForWorkload("avf_terminal_launch"));
        assertFalse(manager.evictForWorkload("avf_terminal_launch"));
        assertEquals(5, releases.get());
        assertEquals("avf_terminal_launch", manager.lastEvictionReason());

        totalRam.set(12_288L);
        availRam.set(5_000L);
        lowMem.set(false);
        JSONObject status = manager.statusJson(true, true, "/tmp/local-llm.sock");
        assertEquals(12_288L, status.getLong("deviceRamMb"));
        assertEquals(5_000L, status.getLong("availableRamMb"));
        assertFalse(status.getBoolean("lowMemory"));
        assertFalse(status.getBoolean("constrainedRamDevice"));
        assertEquals("avf_terminal_launch", status.getString("lastEvictionReason"));
        assertTrue(status.getLong("lastEvictionAtMs") > 0L);

        totalRam.set(8_192L);
        assertTrue(manager.statusJson(true, true, "/tmp/local-llm.sock").getBoolean("constrainedRamDevice"));
    }

    @Test public void catalogRpcUsesLiveMetricsAndMemoryAdmissionGuardsColdLoads() throws Exception {
        Path tempDir = Files.createTempDirectory("llm-");
        Path modelsDir = tempDir.resolve("models");
        Path socketPath = tempDir.resolve("ipc/local-llm.sock");
        java.util.concurrent.atomic.AtomicLong totalRam = new java.util.concurrent.atomic.AtomicLong(6_000L);
        java.util.concurrent.atomic.AtomicLong freeDisk = new java.util.concurrent.atomic.AtomicLong(2_000L);
        java.util.concurrent.atomic.AtomicLong availRam = new java.util.concurrent.atomic.AtomicLong(1_024L);
        AtomicBoolean lowMem = new AtomicBoolean(false);

        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            modelsDir.toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return totalRam.get(); }
                @Override public long freeDiskMb() { return freeDisk.get(); }
                @Override public long availableRamMb() { return availRam.get(); }
                @Override public boolean isLowMemory() { return lowMem.get(); }
            },
            (url, resumeFrom) -> { throw new IOException("Offline test"); }
        );

        AlphaLocalLlmCatalog.ModelEntry gemma = AlphaLocalLlmCatalog.defaultChatModel();
        Path gemmaFile = manager.modelFile(gemma).toPath();
        Files.createDirectories(gemmaFile.getParent());
        createSparseFile(gemmaFile, gemma.sizeBytes());

        AtomicInteger openContexts = new AtomicInteger(0);
        AlphaLocalInferenceHost.NativeLlmEngine fakeEngine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            private long nextHandle = 500L;
            @Override public boolean isAvailable() { return true; }
            @Override public boolean isEmbedAvailable() { return true; }
            @Override public long openContext(String bundleDir) {
                openContexts.incrementAndGet();
                return ++nextHandle;
            }
            @Override public void closeContext(long contextHandle) {}
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return new int[] { 1, 2 }; }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                return 601L;
            }
            @Override public void prefill(long streamHandle, int[] tokens) {}
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                return "{\"text\":\"Warm ok<end_of_turn>\",\"done\":true,\"nout\":2}";
            }
            @Override public void resetStream(long streamHandle) {}
            @Override public void closeStream(long streamHandle) {}
            @Override public float[] embed(long contextHandle, byte[] textUtf8, int pooling) {
                return new float[] { 0.1f, 0.2f, 0.3f };
            }
        };

        AlphaLocalInferenceHost host = new AlphaLocalInferenceHost(
            socketPath,
            manager,
            fakeEngine,
            hostUnixSocketServerFactory(),
            0L
        );
        host.start();
        try (SocketChannel client = openHostUnixClient(socketPath)) {
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(client), StandardCharsets.UTF_8));
            BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(client), StandardCharsets.UTF_8));

            out.write(new JSONObject().put("id", "cat-1").put("op", "catalog").toString());
            out.write('\n');
            out.flush();
            JSONObject catLow = new JSONObject(in.readLine());
            assertTrue(catLow.getBoolean("ok"));
            assertEquals(6_000L, catLow.getLong("deviceRamMb"));
            assertEquals(2_000L, catLow.getLong("freeDiskMb"));
            assertEquals("constrained", catLow.getString("ramTier"));
            JSONObject gemmaLowFit = findCatalogModel(catLow.getJSONArray("models"), gemma.id()).getJSONObject("fit");
            JSONObject bgeLowFit = findCatalogModel(catLow.getJSONArray("models"), AlphaLocalLlmCatalog.DEFAULT_EMBEDDING_ID).getJSONObject("fit");
            assertFalse(gemmaLowFit.getBoolean("fitsDisk"));
            assertFalse(gemmaLowFit.getBoolean("fits"));
            assertTrue(bgeLowFit.getBoolean("fitsDisk"));
            assertTrue(bgeLowFit.getBoolean("fits"));

            availRam.set(3_072L);
            assertFalse(gemmaLowFit.getBoolean("fitsRam"));
            var lowTotal = host.loadModel(gemma.id());
            assertEquals(AlphaLocalInferenceHost.ERROR_INSUFFICIENT_MEMORY, lowTotal.getString("code"));
            assertThrows(AlphaLocalInferenceHost.InsufficientMemoryException.class, () ->
                host.generate(gemma.id(), List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Hi")), List.of(), 8, 0f, null));
            var activation = assertThrows(AlphaLocalModelManager.ModelRefusedException.class, () ->
                host.activateModel(manager.prepareActivation(gemma)));
            assertEquals(AlphaLocalInferenceHost.ERROR_INSUFFICIENT_MEMORY, activation.code);
            assertEquals(0, openContexts.get());
            assertTrue(manager.isInstalled(gemma));
            availRam.set(1_024L);
            totalRam.set(8_192L);
            freeDisk.set(50_000L);
            out.write(new JSONObject().put("id", "cat-2").put("op", "catalog").toString());
            out.write('\n');
            out.flush();
            JSONObject catOk = new JSONObject(in.readLine());
            assertTrue(catOk.getBoolean("ok"));
            assertEquals(8_192L, catOk.getLong("deviceRamMb"));
            assertEquals(50_000L, catOk.getLong("freeDiskMb"));
            JSONObject gemmaOkFit = findCatalogModel(catOk.getJSONArray("models"), gemma.id()).getJSONObject("fit");
            assertTrue(gemmaOkFit.getBoolean("fitsDisk"));
            assertTrue(gemmaOkFit.getBoolean("fits"));

            out.write(new JSONObject().put("id", "load-low").put("op", "load").put("modelId", gemma.id()).toString());
            out.write('\n');
            out.flush();
            JSONObject loadLow = new JSONObject(in.readLine());
            assertFalse(loadLow.getBoolean("ok"));
            assertEquals(AlphaLocalInferenceHost.ERROR_INSUFFICIENT_MEMORY, loadLow.getString("code"));
            assertEquals(0, openContexts.get());

            out.write(new JSONObject()
                .put("id", "gen-low")
                .put("op", "generate")
                .put("modelId", gemma.id())
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "Hi")))
                .toString());
            out.write('\n');
            out.flush();
            JSONObject genLow = new JSONObject(in.readLine());
            assertFalse(genLow.getBoolean("ok"));
            assertEquals(AlphaLocalInferenceHost.ERROR_INSUFFICIENT_MEMORY, genLow.getString("code"));
            assertEquals(0, openContexts.get());

            out.write(new JSONObject()
                .put("id", "stream-low")
                .put("op", "generate_stream")
                .put("modelId", gemma.id())
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "Hi")))
                .toString());
            out.write('\n');
            out.flush();
            JSONObject streamLow = new JSONObject(in.readLine());
            assertFalse(streamLow.getBoolean("ok"));
            assertEquals("error", streamLow.getString("event"));
            assertEquals(AlphaLocalInferenceHost.ERROR_INSUFFICIENT_MEMORY, streamLow.getString("code"));
            assertEquals(0, openContexts.get());

            availRam.set(4_096L);
            lowMem.set(true);
            out.write(new JSONObject().put("id", "load-flag").put("op", "load").put("modelId", gemma.id()).toString());
            out.write('\n');
            out.flush();
            JSONObject loadFlag = new JSONObject(in.readLine());
            assertFalse(loadFlag.getBoolean("ok"));
            assertEquals(AlphaLocalInferenceHost.ERROR_INSUFFICIENT_MEMORY, loadFlag.getString("code"));
            assertEquals(0, openContexts.get());

            lowMem.set(false);
            availRam.set(3_072L);
            out.write(new JSONObject().put("id", "load-ok").put("op", "load").put("modelId", gemma.id()).toString());
            out.write('\n');
            out.flush();
            JSONObject loadOk = new JSONObject(in.readLine());
            assertTrue(loadOk.getBoolean("ok"));
            assertTrue(loadOk.getBoolean("loaded"));
            assertEquals(1, openContexts.get());

            availRam.set(512L);
            out.write(new JSONObject().put("id", "load-warm").put("op", "load").put("modelId", gemma.id()).toString());
            out.write('\n');
            out.flush();
            JSONObject loadWarm = new JSONObject(in.readLine());
            assertTrue(loadWarm.getBoolean("ok"));
            assertEquals(1, openContexts.get());

            out.write(new JSONObject()
                .put("id", "gen-warm")
                .put("op", "generate")
                .put("modelId", gemma.id())
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "Warm")))
                .toString());
            out.write('\n');
            out.flush();
            JSONObject genWarm = new JSONObject(in.readLine());
            assertTrue(genWarm.getBoolean("ok"));
            assertEquals("Warm ok", genWarm.getString("text"));
            assertEquals(1, openContexts.get());

            availRam.set(128L);
            out.write(new JSONObject()
                .put("id", "emb-low")
                .put("op", "embed")
                .put("modelId", AlphaLocalLlmCatalog.DEFAULT_EMBEDDING_ID)
                .put("text", "Alpha")
                .toString());
            out.write('\n');
            out.flush();
            JSONObject embLow = new JSONObject(in.readLine());
            assertFalse(embLow.getBoolean("ok"));
            assertEquals(AlphaLocalInferenceHost.ERROR_INSUFFICIENT_MEMORY, embLow.getString("code"));

            availRam.set(512L);
            out.write(new JSONObject()
                .put("id", "emb-ok")
                .put("op", "embed")
                .put("modelId", AlphaLocalLlmCatalog.DEFAULT_EMBEDDING_ID)
                .put("text", "Alpha")
                .toString());
            out.write('\n');
            out.flush();
            JSONObject embOk = new JSONObject(in.readLine());
            assertTrue(embOk.getBoolean("ok"));
            assertEquals(3, embOk.getInt("dimensions"));

            host.unload();
            availRam.set(-1L);
            out.write(new JSONObject().put("id", "load-unknown").put("op", "load").put("modelId", gemma.id()).toString());
            out.write('\n');
            out.flush();
            JSONObject loadUnknown = new JSONObject(in.readLine());
            assertTrue(loadUnknown.getBoolean("ok"));
        } finally {
            host.stop();
        }
    }

    @Test public void idleUnloadReleasesWeightsAfterInactivityWithoutInterruptingActiveTurn() throws Exception {
        Path tempDir = Files.createTempDirectory("llm-");
        Path socketPath = tempDir.resolve("ipc/local-llm.sock");
        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            tempDir.resolve("models").toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 8_192L; }
                @Override public long freeDiskMb() { return 50_000L; }
                @Override public long availableRamMb() { return 4_096L; }
            },
            (url, resumeFrom) -> { throw new IOException("Offline test"); }
        );

        AtomicInteger openContexts = new AtomicInteger(0);
        AtomicInteger closedContexts = new AtomicInteger(0);
        AtomicInteger closedStreams = new AtomicInteger(0);
        AtomicBoolean slowNextTurn = new AtomicBoolean(false);
        CountDownLatch slowEntered = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);

        AlphaLocalInferenceHost.NativeLlmEngine engine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            private long nextHandle = 800L;
            @Override public boolean isAvailable() { return true; }
            @Override public boolean isEmbedAvailable() { return true; }
            @Override public long openContext(String bundleDir) {
                openContexts.incrementAndGet();
                return ++nextHandle;
            }
            @Override public void closeContext(long contextHandle) {
                closedContexts.incrementAndGet();
            }
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return new int[] { 1, 2 }; }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                return 901L;
            }
            @Override public void prefill(long streamHandle, int[] tokens) {}
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                if (slowNextTurn.compareAndSet(true, false)) {
                    slowEntered.countDown();
                    try {
                        assertTrue(releaseSlow.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    return "{\"text\":\"Active ok<end_of_turn>\",\"done\":true,\"nout\":2}";
                }
                return "{\"text\":\"Idle ok<end_of_turn>\",\"done\":true,\"nout\":2}";
            }
            @Override public void resetStream(long streamHandle) {}
            @Override public void closeStream(long streamHandle) {
                closedStreams.incrementAndGet();
            }
            @Override public float[] embed(long contextHandle, byte[] textUtf8, int pooling) {
                return new float[] { 0.5f, 0.5f };
            }
        };

        AlphaLocalInferenceHost host = new AlphaLocalInferenceHost(
            socketPath,
            manager,
            engine,
            hostUnixSocketServerFactory(),
            120L
        );
        host.start();
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            assertEquals(120L, host.idleUnloadMs());
            String modelId = AlphaLocalLlmCatalog.DEFAULT_MODEL_ID;
            List<AlphaLocalChatTemplate.ChatMessage> msg = List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Ping"));

            AlphaLocalChatTemplate.ParsedCompletion first = host.generate(modelId, msg, List.of(), 16, 0.0f, null);
            assertEquals("Idle ok", first.text());
            float[] vec = host.embed(AlphaLocalLlmCatalog.DEFAULT_EMBEDDING_ID, "Remember", AlphaLocalInferenceHost.POOLING_CLS);
            assertEquals(2, vec.length);
            assertEquals(2, openContexts.get());
            assertEquals(0, closedContexts.get());

            awaitAtomicCountAtLeast(closedContexts, 2);
            assertEquals(1, closedStreams.get());

            try (SocketChannel client = openHostUnixClient(socketPath)) {
                BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(client), StandardCharsets.UTF_8));
                BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(client), StandardCharsets.UTF_8));
                out.write(new JSONObject().put("id", "st-idle").put("op", "status").toString());
                out.write('\n');
                out.flush();
                JSONObject statusAfterIdle = new JSONObject(in.readLine());
                assertTrue(statusAfterIdle.getBoolean("ok"));
                assertTrue(statusAfterIdle.isNull("loadedModelId"));
                assertTrue(statusAfterIdle.isNull("loadedEmbeddingModelId"));
            }

            slowNextTurn.set(true);
            Future<AlphaLocalChatTemplate.ParsedCompletion> slowFuture = exec.submit(() ->
                host.generate(modelId, msg, List.of(), 16, 0.0f, null)
            );
            assertTrue(slowEntered.await(5, TimeUnit.SECONDS));
            assertEquals(3, openContexts.get());

            Thread.sleep(300L);
            assertEquals(2, closedContexts.get());
            assertTrue(host.isGenerating());

            releaseSlow.countDown();
            AlphaLocalChatTemplate.ParsedCompletion activeResult = slowFuture.get(5, TimeUnit.SECONDS);
            assertEquals("Active ok", activeResult.text());
            assertFalse(host.isGenerating());

            awaitAtomicCountAtLeast(closedContexts, 3);
        } finally {
            releaseSlow.countDown();
            exec.shutdownNow();
            host.stop();
        }
    }

    @Test public void catalogDynamicContextTokensScalesWithLiveRamAndHysteresis() {
        AlphaLocalLlmCatalog.ModelEntry gemma = AlphaLocalLlmCatalog.defaultChatModel();
        AlphaLocalLlmCatalog.ModelEntry bge = AlphaLocalLlmCatalog.byId(AlphaLocalLlmCatalog.DEFAULT_EMBEDDING_ID);

        assertEquals(8192, AlphaLocalLlmCatalog.recommendedContextTokens(gemma, 7326L, -1L, 0));
        assertEquals(4096, AlphaLocalLlmCatalog.recommendedContextTokens(gemma, 7326L, 2400L, 0));
        assertEquals(4096, AlphaLocalLlmCatalog.recommendedContextTokens(gemma, 7326L, 2400L, 8192));
        assertEquals(8192, AlphaLocalLlmCatalog.recommendedContextTokens(gemma, 7326L, 3600L, 4096));
        assertEquals(8192, AlphaLocalLlmCatalog.recommendedContextTokens(gemma, 7326L, 3000L, 8192));
        assertEquals(4096, AlphaLocalLlmCatalog.recommendedContextTokens(gemma, 7326L, 3000L, 4096));
        assertEquals(4096, AlphaLocalLlmCatalog.recommendedContextTokens(gemma, 7326L, 3000L, 0));

        assertEquals(16384, AlphaLocalLlmCatalog.recommendedContextTokens(gemma, 12288L, 4096L, 0));
        assertEquals(4096, AlphaLocalLlmCatalog.recommendedContextTokens(gemma, 12288L, 2400L, 16384));
        assertEquals(16384, AlphaLocalLlmCatalog.recommendedContextTokens(gemma, 12288L, 3000L, 16384));

        assertEquals(4096, AlphaLocalLlmCatalog.recommendedContextTokens(gemma, 6144L, 4096L, 0));
        assertEquals(512, AlphaLocalLlmCatalog.recommendedContextTokens(bge, 7326L, 2400L, 0));
    }

    @Test public void inferenceHostDynamicallyCapsKvContextWithHysteresisAndReportsActiveContextTokens() throws Exception {
        Path tempDir = Files.createTempDirectory("llm-");
        Path socketPath = tempDir.resolve("ipc/local-llm.sock");
        java.util.concurrent.atomic.AtomicLong liveAvailableRamMb = new java.util.concurrent.atomic.AtomicLong(3600L);
        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            tempDir.resolve("models").toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 7326L; }
                @Override public long freeDiskMb() { return 100_000L; }
                @Override public long availableRamMb() { return liveAvailableRamMb.get(); }
            },
            (url, resumeFrom) -> { throw new IOException("Offline test"); }
        );

        List<Integer> configuredContextSizes = new ArrayList<>();
        AtomicInteger openStreams = new AtomicInteger(0);
        AtomicInteger resetStreams = new AtomicInteger(0);
        AtomicInteger closeStreams = new AtomicInteger(0);

        AlphaLocalInferenceHost.NativeLlmEngine fakeEngine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            private long nextStream = 500L;
            @Override public boolean isAvailable() { return true; }
            @Override public long openContext(String bundleDir) { return 101L; }
            @Override public void closeContext(long contextHandle) {}
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return new int[] { 1, 2 }; }
            @Override public void configureContextTokens(int contextTokens) { configuredContextSizes.add(contextTokens); }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                openStreams.incrementAndGet();
                return ++nextStream;
            }
            @Override public void prefill(long streamHandle, int[] tokens) {}
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                return "{\"text\":\"ok<end_of_turn>\",\"done\":true,\"nout\":1}";
            }
            @Override public void resetStream(long streamHandle) { resetStreams.incrementAndGet(); }
            @Override public void closeStream(long streamHandle) { closeStreams.incrementAndGet(); }
        };

        AlphaLocalInferenceHost host = new AlphaLocalInferenceHost(socketPath, manager, fakeEngine, hostUnixSocketServerFactory());
        host.start();
        try {
            List<AlphaLocalChatTemplate.ChatMessage> messages = List.of(
                new AlphaLocalChatTemplate.ChatMessage("user", "Hello", null, null, List.of())
            );

            host.generate(AlphaLocalLlmCatalog.DEFAULT_MODEL_ID, messages, null, 64, 0.2f, null);
            assertEquals(List.of(8192), configuredContextSizes);
            assertEquals(8192, host.activeContextTokens());
            assertEquals(1, openStreams.get());

            try (SocketChannel client = openHostUnixClient(socketPath)) {
                BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(client), StandardCharsets.UTF_8));
                BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(client), StandardCharsets.UTF_8));
                out.write(new JSONObject().put("id", "st-1").put("op", "status").toString());
                out.write('\n');
                out.flush();
                JSONObject statusResp = new JSONObject(in.readLine());
                assertTrue(statusResp.getBoolean("ok"));
                assertEquals(8192, statusResp.getInt("activeContextTokens"));
                JSONObject gemmaItem = findCatalogModel(statusResp.getJSONArray("models"), AlphaLocalLlmCatalog.DEFAULT_MODEL_ID);
                assertEquals(8192, gemmaItem.getJSONObject("fit").getInt("recommendedContextTokens"));
            }

            liveAvailableRamMb.set(3000L);
            host.generate(AlphaLocalLlmCatalog.DEFAULT_MODEL_ID, messages, null, 64, 0.2f, null);
            assertEquals(1, openStreams.get());
            assertEquals(1, resetStreams.get());
            assertEquals(0, closeStreams.get());
            assertEquals(8192, host.activeContextTokens());

            liveAvailableRamMb.set(2400L);
            host.generate(AlphaLocalLlmCatalog.DEFAULT_MODEL_ID, messages, null, 64, 0.2f, null);
            assertEquals(List.of(8192, 4096), configuredContextSizes);
            assertEquals(2, openStreams.get());
            assertEquals(1, closeStreams.get());
            assertEquals(4096, host.activeContextTokens());
            JSONObject tightStatus = manager.statusJson(true, true, socketPath.toString());
            assertEquals(
                4096,
                findCatalogModel(tightStatus.getJSONArray("models"), AlphaLocalLlmCatalog.DEFAULT_MODEL_ID)
                    .getJSONObject("fit")
                    .getInt("recommendedContextTokens")
            );

            liveAvailableRamMb.set(3500L);
            host.generate(AlphaLocalLlmCatalog.DEFAULT_MODEL_ID, messages, null, 64, 0.2f, null);
            assertEquals(List.of(8192, 4096, 8192), configuredContextSizes);
            assertEquals(3, openStreams.get());
            assertEquals(2, closeStreams.get());
            assertEquals(8192, host.activeContextTokens());
        } finally {
            host.stop();
        }
    }

    @Test public void inferenceHostReleasesVisionMmprojAfterTurnUnderTightRamAndKeepsWarmWithHeadroom() throws Exception {
        Path tempDir = Files.createTempDirectory("llm-");
        Path modelsDir = tempDir.resolve("models");
        Path socketPath = tempDir.resolve("ipc/local-llm.sock");
        AlphaLocalLlmCatalog.ModelEntry gemma = AlphaLocalLlmCatalog.defaultChatModel();
        AlphaLocalLlmCatalog.Artifact vision = gemma.optionalArtifacts().get(1);
        Path gemmaDir = modelsDir.resolve(gemma.id());
        Files.createDirectories(gemmaDir.resolve("vision"));
        Files.write(gemmaDir.resolve(vision.relativePath()), new byte[] { 5, 6, 7, 8 });

        java.util.concurrent.atomic.AtomicLong liveAvailableRamMb = new java.util.concurrent.atomic.AtomicLong(2400L);
        AtomicBoolean failVision = new AtomicBoolean(false);
        AtomicBoolean removeProjectorOnOpen = new AtomicBoolean(false);
        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            modelsDir.toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 7326L; }
                @Override public long freeDiskMb() { return 100_000L; }
                @Override public long availableRamMb() { return liveAvailableRamMb.get(); }
            },
            (url, resumeFrom) -> { throw new IOException("Offline test"); }
        );

        List<String> events = new ArrayList<>();
        List<Integer> visionContextSizes = new ArrayList<>();
        AtomicInteger closedContexts = new AtomicInteger(0);

        AlphaLocalInferenceHost.NativeLlmEngine fakeEngine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            private long nextCtx = 100L;
            private long nextStream = 500L;
            @Override public boolean isAvailable() { return true; }
            @Override public boolean isVisionAvailable() { return true; }
            @Override public long openContext(String bundleDir) {
                events.add("openContext");
                if (removeProjectorOnOpen.get()) assertTrue(gemmaDir.resolve(vision.relativePath()).toFile().delete());
                return ++nextCtx;
            }
            @Override public void closeContext(long contextHandle) {
                closedContexts.incrementAndGet();
                events.add("closeContext");
            }
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return new int[] { 1, 2 }; }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                events.add("openStream");
                return ++nextStream;
            }
            @Override public void prefill(long streamHandle, int[] tokens) {}
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                return "{\"text\":\"hi<end_of_turn>\",\"done\":true,\"nout\":1}";
            }
            @Override public void resetStream(long streamHandle) {}
            @Override public void closeStream(long streamHandle) {
                events.add("closeStream");
            }
            @Override public void configureVisionContextTokens(int contextTokens) {
                visionContextSizes.add(contextTokens);
            }
            @Override public String describeImage(long contextHandle, byte[] imageBytes, String mmprojPath, String prompt) {
                events.add("describeImage");
                if (failVision.get()) {
                    throw new RuntimeException("simulated native vision failure");
                }
                return "screen summary";
            }
        };

        AlphaLocalInferenceHost host = hostWithPinnedCompanions(socketPath, manager, fakeEngine, AlphaLocalInferenceHost.DEFAULT_IDLE_UNLOAD_MS);
        try {
            List<AlphaLocalChatTemplate.ChatMessage> messages = List.of(
                new AlphaLocalChatTemplate.ChatMessage("user", "Warm text", null, null, List.of())
            );
            host.generate(gemma.id(), messages, null, 64, 0.2f, null);
            assertEquals(0, closedContexts.get());

            String summary = host.describeImage(gemma.id(), new byte[] { 1, 2, 3 }, "What is shown?");
            assertEquals("screen summary", summary);
            assertEquals(List.of(2048), visionContextSizes);
            assertEquals(1, closedContexts.get());
            assertEquals(
                List.of("openContext", "openStream", "closeStream", "describeImage", "closeContext"),
                events
            );

            failVision.set(true);
            try {
                host.describeImage(gemma.id(), new byte[] { 1, 2, 3 }, "Trigger error");
                fail("Expected RuntimeException");
            } catch (RuntimeException expected) {
                assertEquals("simulated native vision failure", expected.getMessage());
            }
            assertEquals(2, closedContexts.get());

            failVision.set(false);
            liveAvailableRamMb.set(4500L);
            host.generate(gemma.id(), messages, null, 64, 0.2f, null);
            String warmSummary = host.describeImage(gemma.id(), new byte[] { 4, 5, 6 }, "Describe warm");
            assertEquals("screen summary", warmSummary);
            assertEquals(List.of(2048, 2048, 4096), visionContextSizes);
            assertEquals(2, closedContexts.get());

            assertTrue(host.onTrimMemory(80));
            removeProjectorOnOpen.set(true);
            assertThrows(IOException.class, () -> host.describeImage(gemma.id(), new byte[] { 1 }, "Describe"));
            assertEquals(3, events.stream().filter("describeImage"::equals).count());
            assertEquals(4, closedContexts.get());
        } finally {
            host.stop();
        }
    }

    @Test public void kvPrefixReuseTrimsOnlyDivergentTailAndFallsBackSafely() throws Exception {
        assertEquals(0, AlphaLocalInferenceHost.commonPrefixLength(null, new int[] { 1, 2 }));
        assertEquals(0, AlphaLocalInferenceHost.commonPrefixLength(new int[] { 1 }, new int[] { 1 }));
        assertEquals(2, AlphaLocalInferenceHost.commonPrefixLength(new int[] { 1, 2, 3 }, new int[] { 1, 2, 3 }));
        assertEquals(3, AlphaLocalInferenceHost.commonPrefixLength(new int[] { 10, 20, 30, 40 }, new int[] { 10, 20, 30, 99, 100 }));

        Path tempDir = Files.createTempDirectory("llm-");
        Path socketPath = tempDir.resolve("ipc/local-llm.sock");
        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            tempDir.resolve("models").toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 8_192L; }
                @Override public long freeDiskMb() { return 50_000L; }
                @Override public long availableRamMb() { return 4_096L; }
            },
            (url, resumeFrom) -> { throw new IOException("Offline test"); }
        );

        AtomicReference<int[]> nextTokens = new AtomicReference<>(new int[] { 10, 20, 30, 40, 50 });
        AtomicInteger forcedKeepReturn = new AtomicInteger(Integer.MIN_VALUE);
        List<int[]> prefilledBatches = new ArrayList<>();
        List<Integer> resetKeepRequests = new ArrayList<>();
        AtomicInteger fullResets = new AtomicInteger(0);
        AtomicInteger openStreams = new AtomicInteger(0);

        AlphaLocalInferenceHost.NativeLlmEngine engine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            @Override public boolean isAvailable() { return true; }
            @Override public long openContext(String bundleDir) { return 901L; }
            @Override public void closeContext(long contextHandle) {}
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return nextTokens.get(); }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                return 950L + openStreams.incrementAndGet();
            }
            @Override public void prefill(long streamHandle, int[] tokens) {
                prefilledBatches.add(Arrays.copyOf(tokens, tokens.length));
            }
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                return "{\"text\":\"Prefix ok<end_of_turn>\",\"done\":true,\"nout\":2}";
            }
            @Override public void resetStream(long streamHandle) { fullResets.incrementAndGet(); }
            @Override public boolean tryResetStream(long streamHandle) {
                fullResets.incrementAndGet();
                return true;
            }
            @Override public int resetStreamKeep(long streamHandle, int nKeep) {
                resetKeepRequests.add(nKeep);
                int override = forcedKeepReturn.get();
                return override == Integer.MIN_VALUE ? nKeep : override;
            }
            @Override public void closeStream(long streamHandle) {}
        };

        AlphaLocalInferenceHost host = new AlphaLocalInferenceHost(socketPath, manager, engine, hostUnixSocketServerFactory(), 0L);
        host.start();
        try (SocketChannel client = openHostUnixClient(socketPath)) {
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(client), StandardCharsets.UTF_8));
            BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(client), StandardCharsets.UTF_8));
            String modelId = AlphaLocalLlmCatalog.DEFAULT_MODEL_ID;

            out.write(new JSONObject()
                .put("id", "t1")
                .put("op", "generate")
                .put("modelId", modelId)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "Turn 1")))
                .toString());
            out.write('\n');
            out.flush();
            JSONObject r1 = new JSONObject(in.readLine());
            assertTrue(r1.getBoolean("ok"));
            assertTrue(r1.getBoolean("coldLoad"));
            assertEquals(0, r1.getInt("reusedPrefixTokens"));
            assertEquals(0, host.lastGenerationMetrics().reusedPrefixTokens());
            assertEquals(1, prefilledBatches.size());
            assertTrue(Arrays.equals(new int[] { 10, 20, 30, 40, 50 }, prefilledBatches.get(0)));
            assertEquals(0, fullResets.get());
            assertTrue(resetKeepRequests.isEmpty());

            nextTokens.set(new int[] { 10, 20, 30, 60, 70 });
            out.write(new JSONObject()
                .put("id", "t2")
                .put("op", "generate")
                .put("modelId", modelId)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "Turn 2")))
                .toString());
            out.write('\n');
            out.flush();
            JSONObject r2 = new JSONObject(in.readLine());
            assertTrue(r2.getBoolean("ok"));
            assertFalse(r2.getBoolean("coldLoad"));
            assertEquals(3, r2.getInt("reusedPrefixTokens"));
            assertEquals(3, host.lastGenerationMetrics().reusedPrefixTokens());
            assertEquals(List.of(3), resetKeepRequests);
            assertEquals(0, fullResets.get());
            assertEquals(1, openStreams.get());
            assertTrue(Arrays.equals(new int[] { 60, 70 }, prefilledBatches.get(1)));

            nextTokens.set(new int[] { 10, 20, 30, 60, 70 });
            AlphaLocalChatTemplate.ParsedCompletion r3 = host.generate(
                modelId,
                List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Turn 3 identical")),
                List.of(),
                32,
                0.2f,
                null
            );
            assertEquals("Prefix ok", r3.text());
            assertEquals(4, host.lastGenerationMetrics().reusedPrefixTokens());
            assertEquals(List.of(3, 4), resetKeepRequests);
            assertTrue(Arrays.equals(new int[] { 70 }, prefilledBatches.get(2)));
            assertEquals(0, fullResets.get());

            nextTokens.set(new int[] { 99, 98, 97 });
            host.generate(modelId, List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Divergent")), List.of(), 32, 0.2f, null);
            assertEquals(0, host.lastGenerationMetrics().reusedPrefixTokens());
            assertEquals(List.of(3, 4), resetKeepRequests);
            assertEquals(1, fullResets.get());
            assertTrue(Arrays.equals(new int[] { 99, 98, 97 }, prefilledBatches.get(3)));

            forcedKeepReturn.set(0);
            nextTokens.set(new int[] { 99, 98, 91 });
            host.generate(modelId, List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "SWA clear")), List.of(), 32, 0.2f, null);
            assertEquals(0, host.lastGenerationMetrics().reusedPrefixTokens());
            assertEquals(List.of(3, 4, 2), resetKeepRequests);
            assertEquals(1, fullResets.get());
            assertTrue(Arrays.equals(new int[] { 99, 98, 91 }, prefilledBatches.get(4)));

            forcedKeepReturn.set(-1);
            nextTokens.set(new int[] { 99, 98, 92 });
            host.generate(modelId, List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Unsupported keep")), List.of(), 32, 0.2f, null);
            assertEquals(0, host.lastGenerationMetrics().reusedPrefixTokens());
            assertEquals(2, fullResets.get());
            assertTrue(Arrays.equals(new int[] { 99, 98, 92 }, prefilledBatches.get(5)));

            forcedKeepReturn.set(999);
            nextTokens.set(new int[] { 99, 98, 93 });
            host.generate(modelId, List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Out of bounds keep")), List.of(), 32, 0.2f, null);
            assertEquals(0, host.lastGenerationMetrics().reusedPrefixTokens());
            assertEquals(3, fullResets.get());
            assertTrue(Arrays.equals(new int[] { 99, 98, 93 }, prefilledBatches.get(6)));

            forcedKeepReturn.set(Integer.MIN_VALUE);
            host.unload();
            nextTokens.set(new int[] { 99, 98, 93 });
            host.generate(modelId, List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Post unload")), List.of(), 32, 0.2f, null);
            assertEquals(0, host.lastGenerationMetrics().reusedPrefixTokens());
            assertTrue(host.lastGenerationMetrics().coldLoad());
            assertEquals(2, openStreams.get());
            assertTrue(Arrays.equals(new int[] { 99, 98, 93 }, prefilledBatches.get(7)));
        } finally {
            host.stop();
        }
    }

    @Test public void chunkedPrefillAbortsOnUdsCancelBetweenBatchesAndReusesPrefilledPrefix() throws Exception {
        Path tempDir = Files.createTempDirectory("llm-");
        Path socketPath = tempDir.resolve("ipc/local-llm.sock");
        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            tempDir.resolve("models").toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 8_192L; }
                @Override public long freeDiskMb() { return 50_000L; }
                @Override public long availableRamMb() { return 4_096L; }
            },
            (url, resumeFrom) -> { throw new IOException("Offline test"); }
        );

        int[] longPrompt = new int[1300];
        for (int i = 0; i < longPrompt.length; i++) {
            longPrompt[i] = 1000 + i;
        }
        int[] followUpPrompt = new int[600];
        System.arraycopy(longPrompt, 0, followUpPrompt, 0, 512);
        for (int i = 512; i < followUpPrompt.length; i++) {
            followUpPrompt[i] = 9000 + i;
        }

        AtomicReference<int[]> currentTokens = new AtomicReference<>(longPrompt);
        CountDownLatch chunkOneStarted = new CountDownLatch(1);
        CountDownLatch releaseChunkOne = new CountDownLatch(1);
        List<Integer> prefillChunkSizes = new ArrayList<>();
        List<Integer> resetKeepCalls = new ArrayList<>();
        AtomicInteger decodeSteps = new AtomicInteger(0);
        AtomicInteger closeStreams = new AtomicInteger(0);

        AlphaLocalInferenceHost.NativeLlmEngine engine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            @Override public boolean isAvailable() { return true; }
            @Override public long openContext(String bundleDir) { return 1101L; }
            @Override public void closeContext(long contextHandle) {}
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return currentTokens.get(); }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                return 1201L;
            }
            @Override public void prefill(long streamHandle, int[] tokens) {
                prefillChunkSizes.add(tokens.length);
                if (prefillChunkSizes.size() == 1) {
                    chunkOneStarted.countDown();
                    try {
                        assertTrue(releaseChunkOne.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                decodeSteps.incrementAndGet();
                return "{\"text\":\"Recovered<end_of_turn>\",\"done\":true,\"nout\":2}";
            }
            @Override public void resetStream(long streamHandle) {}
            @Override public int resetStreamKeep(long streamHandle, int nKeep) {
                resetKeepCalls.add(nKeep);
                return nKeep;
            }
            @Override public void closeStream(long streamHandle) { closeStreams.incrementAndGet(); }
        };

        AlphaLocalInferenceHost host = new AlphaLocalInferenceHost(socketPath, manager, engine, hostUnixSocketServerFactory(), 0L);
        host.start();
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            String modelId = AlphaLocalLlmCatalog.DEFAULT_MODEL_ID;
            Future<AlphaLocalChatTemplate.ParsedCompletion> cancelledTurn = exec.submit(() -> host.generate(
                modelId,
                List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Long prompt")),
                List.of(),
                32,
                0.0f,
                null
            ));
            assertTrue(chunkOneStarted.await(5, TimeUnit.SECONDS));

            try (SocketChannel cancelClient = openHostUnixClient(socketPath)) {
                BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(cancelClient), StandardCharsets.UTF_8));
                BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(cancelClient), StandardCharsets.UTF_8));
                out.write(new JSONObject().put("id", "cancel-1").put("op", "cancel").toString());
                out.write('\n');
                out.flush();
                JSONObject cancelResp = new JSONObject(in.readLine());
                assertTrue(cancelResp.getBoolean("ok"));
            }

            releaseChunkOne.countDown();
            AlphaLocalChatTemplate.ParsedCompletion aborted = cancelledTurn.get(5, TimeUnit.SECONDS);
            assertEquals("", aborted.text());
            assertEquals(0, aborted.usage().completionTokens());
            assertEquals(List.of(512), prefillChunkSizes);
            assertEquals(0, decodeSteps.get());
            assertEquals(0, closeStreams.get());

            currentTokens.set(followUpPrompt);
            AlphaLocalChatTemplate.ParsedCompletion next = host.generate(
                modelId,
                List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Follow up")),
                List.of(),
                32,
                0.0f,
                null
            );
            assertEquals("Recovered", next.text());
            assertEquals(List.of(512), resetKeepCalls);
            assertEquals(512, host.lastGenerationMetrics().reusedPrefixTokens());
            assertEquals(List.of(512, 88), prefillChunkSizes);
            assertEquals(1, decodeSteps.get());
            assertEquals(0, closeStreams.get());
        } finally {
            releaseChunkOne.countDown();
            exec.shutdownNow();
            host.stop();
        }
    }

    @Test public void mtpStreamsBypassPrefixKeepAndPrefillInOneBatch() throws Exception {
        Path tempDir = Files.createTempDirectory("llm-");
        Path modelsDir = tempDir.resolve("models");
        Path socketPath = tempDir.resolve("ipc/local-llm.sock");
        AlphaLocalLlmCatalog.ModelEntry gemma = AlphaLocalLlmCatalog.defaultChatModel();
        AlphaLocalLlmCatalog.Artifact mtp = gemma.optionalArtifacts().get(0);
        Path gemmaDir = modelsDir.resolve(gemma.id());
        Files.createDirectories(gemmaDir.resolve("mtp"));
        Files.write(gemmaDir.resolve(mtp.relativePath()), new byte[] { 1, 2, 3, 4 });

        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            modelsDir.toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 8_192L; }
                @Override public long freeDiskMb() { return 50_000L; }
                @Override public long availableRamMb() { return 4_096L; }
            },
            (url, resumeFrom) -> { throw new IOException("Offline test"); }
        );

        AtomicInteger resetKeepCalls = new AtomicInteger(0);
        AtomicInteger fullResets = new AtomicInteger(0);
        List<Integer> prefillLengths = new ArrayList<>();

        AlphaLocalInferenceHost.NativeLlmEngine engine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            @Override public boolean isAvailable() { return true; }
            @Override public long openContext(String bundleDir) { return 1301L; }
            @Override public void closeContext(long contextHandle) {}
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return new int[] { 5, 6, 7, 8 }; }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
                return 1401L;
            }
            @Override public void prefill(long streamHandle, int[] tokens) { prefillLengths.add(tokens.length); }
            @Override public String nextStep(long streamHandle, int maxStepTokens) {
                return "{\"text\":\"Mtp ok<end_of_turn>\",\"done\":true,\"nout\":2}";
            }
            @Override public void resetStream(long streamHandle) { fullResets.incrementAndGet(); }
            @Override public boolean tryResetStream(long streamHandle) {
                fullResets.incrementAndGet();
                return true;
            }
            @Override public int resetStreamKeep(long streamHandle, int nKeep) {
                resetKeepCalls.incrementAndGet();
                return nKeep;
            }
            @Override public void closeStream(long streamHandle) {}
        };

        AlphaLocalInferenceHost host = hostWithPinnedCompanions(socketPath, manager, engine, 0L);
        try {
            List<AlphaLocalChatTemplate.ChatMessage> msgs = List.of(AlphaLocalChatTemplate.ChatMessage.of("user", "Fast"));
            host.generate(gemma.id(), msgs, List.of(), 16, 0.0f, null);
            host.generate(gemma.id(), msgs, List.of(), 16, 0.0f, null);
            assertEquals(0, resetKeepCalls.get());
            assertEquals(1, fullResets.get());
            assertEquals(List.of(4, 4), prefillLengths);
            assertTrue(host.lastGenerationMetrics().mtpActive());
            assertEquals(0, host.lastGenerationMetrics().reusedPrefixTokens());
        } finally {
            host.stop();
        }
    }

    // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
    @Test public void piiWarmScanCacheUnloadAndReloadRunIsolatedFromChatAndEmbedding() throws Exception {
        Path tempDir = Files.createTempDirectory("pii-");
        Path socketPath = tempDir.resolve("p.sock");
        Path detector = tempDir.resolve("nym-pii-multilingual-small.gguf");
        Path router = tempDir.resolve("bert-tiny-pii-router.gguf");
        Files.write(detector, "fake-detector-gguf".getBytes(StandardCharsets.UTF_8));
        Files.write(router, "fake-router-gguf".getBytes(StandardCharsets.UTF_8));

        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            tempDir.toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 8_192L; }
                @Override public long freeDiskMb() { return 100_000L; }
                @Override public long availableRamMb() { return 4_096L; }
            },
            (url, resumeFrom) -> { throw new IOException("Offline test"); }
        );
        AtomicInteger openPiiCalls = new AtomicInteger();
        AtomicInteger closePiiCalls = new AtomicInteger();
        AtomicInteger scanPiiCalls = new AtomicInteger();
        AtomicReference<String> scanReply = new AtomicReference<>("""
            {"ok":true,"routed":true,"routeScores":[0.9],"spans":[
              {"kind":"EMAIL","value":"jane@example.org","startByte":6,"endByte":22,"score":0.98}
            ]}
            """);
        AtomicInteger closeChatCalls = new AtomicInteger();
        AtomicLong nextHandle = new AtomicLong(100L);

        AlphaLocalInferenceHost.NativeLlmEngine engine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            @Override public boolean isAvailable() { return true; }
            @Override public boolean isPiiAvailable() { return true; }
            @Override public long openContext(String bundleDir) { return nextHandle.incrementAndGet(); }
            @Override public void closeContext(long contextHandle) { closeChatCalls.incrementAndGet(); }
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return new int[] { 1, 2 }; }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) { return 77L; }
            @Override public void prefill(long streamHandle, int[] tokens) {}
            @Override public String nextStep(long streamHandle, int maxStepTokens) { return "{\"text\":\"ok\",\"done\":true,\"nout\":1}"; }
            @Override public void resetStream(long streamHandle) {}
            @Override public void closeStream(long streamHandle) {}
            @Override public long openPii(String detectorPath, String routerPathOrNull) {
                openPiiCalls.incrementAndGet();
                return nextHandle.incrementAndGet();
            }
            @Override public void closePii(long contextHandle) {
                closePiiCalls.incrementAndGet();
            }
            @Override public String scanPii(long contextHandle, byte[] utf8, float routeThreshold, float nerThreshold, boolean recallFirst) {
                scanPiiCalls.incrementAndGet();
                String reply = scanReply.get();
                if ("throw".equals(reply)) throw new IllegalStateException("jane@example.org");
                return reply;
            }
        };

        AlphaLocalInferenceHost host = new AlphaLocalInferenceHost(socketPath, manager, engine, hostUnixSocketServerFactory(), 0L);
        host.start();
        try {
            JSONObject initialStatus = firstFrame(socketPath, new JSONObject().put("id", "s0").put("op", "status"));
            assertTrue(initialStatus.getBoolean("ok"));
            assertTrue(initialStatus.getBoolean("piiAvailable"));
            assertFalse(initialStatus.getBoolean("piiLoaded"));

            JSONObject scanBeforeWarm = firstFrame(socketPath, new JSONObject()
                .put("id", "scan0").put("op", "scanPii").put("text", "Email jane@example.org"));
            assertFalse(scanBeforeWarm.getBoolean("ok"));
            assertEquals("PII_SCAN_FAILED", scanBeforeWarm.getString("code"));

            JSONObject warm1 = firstFrame(socketPath, new JSONObject()
                .put("id", "w1").put("op", "warmPii")
                .put("detectorPath", detector.toString())
                .put("routerPath", router.toString()));
            assertTrue(warm1.getBoolean("ok"));
            assertTrue(warm1.getBoolean("loaded"));
            assertFalse(warm1.getBoolean("reused"));
            assertEquals(1, openPiiCalls.get());

            JSONObject warmReuse = firstFrame(socketPath, new JSONObject()
                .put("id", "w2").put("op", "warmPii")
                .put("detectorPath", detector.toString())
                .put("routerPath", router.toString()));
            assertTrue(warmReuse.getBoolean("ok"));
            assertTrue(warmReuse.getBoolean("reused"));
            assertEquals(1, openPiiCalls.get());

            JSONObject scanMiss = firstFrame(socketPath, new JSONObject()
                .put("id", "sc1").put("op", "scanPii")
                .put("text", "Email jane@example.org")
                .put("routeThreshold", 0.5).put("nerThreshold", 0.5).put("recallFirst", false));
            assertTrue(scanMiss.getBoolean("ok"));
            assertFalse(scanMiss.getBoolean("cached"));
            assertEquals(1, scanMiss.getJSONArray("spans").length());
            assertEquals(1, scanPiiCalls.get());

            JSONObject scanHit = firstFrame(socketPath, new JSONObject()
                .put("id", "sc2").put("op", "scanPii")
                .put("text", "Email jane@example.org")
                .put("routeThreshold", 0.5).put("nerThreshold", 0.5).put("recallFirst", false));
            assertTrue(scanHit.getBoolean("ok"));
            assertTrue(scanHit.getBoolean("cached"));
            assertEquals(1, scanPiiCalls.get());

            JSONObject unloaded = firstFrame(socketPath, new JSONObject().put("id", "u1").put("op", "unloadPii"));
            assertTrue(unloaded.getBoolean("ok"));
            assertTrue(unloaded.getBoolean("unloaded"));
            assertEquals(1, closePiiCalls.get());
            assertEquals(0, closeChatCalls.get());
            assertFalse(host.isPiiLoaded());

            JSONObject unloadedAgain = firstFrame(socketPath, new JSONObject().put("id", "u2").put("op", "unloadPii"));
            assertTrue(unloadedAgain.getBoolean("ok"));
            assertFalse(unloadedAgain.getBoolean("unloaded"));
            assertEquals(1, closePiiCalls.get());

            JSONObject warmAfterUnload = firstFrame(socketPath, new JSONObject()
                .put("id", "w3").put("op", "warmPii")
                .put("detectorPath", detector.toString())
                .put("routerPath", router.toString()));
            assertTrue(warmAfterUnload.getBoolean("ok"));
            assertFalse(warmAfterUnload.getBoolean("reused"));
            assertEquals(2, openPiiCalls.get());

            JSONObject scanAfterReload = firstFrame(socketPath, new JSONObject()
                .put("id", "sc3").put("op", "scanPii")
                .put("text", "Email jane@example.org")
                .put("routeThreshold", 0.5).put("nerThreshold", 0.5).put("recallFirst", false));
            assertTrue(scanAfterReload.getBoolean("ok"));
            assertFalse(scanAfterReload.getBoolean("cached"));
            assertEquals(2, scanPiiCalls.get());

            JSONObject scan = new JSONObject().put("id", "retry").put("op", "scanPii").put("text", "📧 jane@example.org");
            JSONObject warm = new JSONObject().put("id", "warm").put("op", "warmPii")
                .put("detectorPath", detector.toString()).put("routerPath", router.toString());
            for (String invalid : Arrays.asList(
                null, "throw", "{jane@example.org",
                "{\"ok\":false,\"error\":\"jane@example.org\",\"routed\":false,\"spans\":[]}",
                "{\"routed\":false,\"spans\":[]}",
                "{\"ok\":\"true\",\"routed\":false,\"spans\":[]}",
                "{\"ok\":true,\"spans\":[]}",
                "{\"ok\":true,\"routed\":true}",
                "{\"ok\":true,\"routed\":true,\"routeScores\":[\"invalid\"],\"spans\":[]}",
                "{\"ok\":true,\"routed\":true,\"spans\":[{\"label\":\"EMAIL\"}]}",
                scanReply.get()
            )) {
                scanReply.set(invalid);
                JSONObject failure = firstFrame(socketPath, scan);
                assertFalse(failure.getBoolean("ok"));
                assertEquals("PII_SCAN_FAILED", failure.getString("code"));
                assertEquals("retry", failure.getString("id"));
                assertFalse(failure.toString().contains("jane@example.org"));
                assertFalse(host.isPiiLoaded());
                assertFalse(firstFrame(socketPath, warm).getBoolean("reused"));
            }
            scanReply.set("""
                {"ok":true,"routed":true,"spans":[
                  {"kind":"EMAIL","value":"jane@example.org","startByte":5,"endByte":21,"score":0.98}
                ]}
                """);
            JSONObject recovered = firstFrame(socketPath, scan);
            assertTrue(recovered.getBoolean("ok"));
            assertFalse(recovered.getBoolean("cached"));
            assertEquals(5, recovered.getJSONArray("spans").getJSONObject(0).getInt("startByte"));
            assertTrue(firstFrame(socketPath, scan).getBoolean("cached"));
            scanReply.set("{\"ok\":true,\"routed\":false,\"spans\":[]}");
            JSONObject skipped = firstFrame(socketPath, scan.put("text", "Hello"));
            assertTrue(skipped.getBoolean("ok"));
            assertFalse(skipped.getBoolean("routed"));
            assertEquals(0, skipped.getJSONArray("spans").length());
            assertEquals(0, closeChatCalls.get());
        } finally {
            host.stop();
        }
    }

    @Test public void piiBatchScanServesLruCacheHitsInOrderAndCapsThreads() throws Exception {
        assertEquals(4, AlphaLocalInferenceHost.resolvePiiThreads(null, 8));
        assertEquals(2, AlphaLocalInferenceHost.resolvePiiThreads(null, 2));
        assertEquals(6, AlphaLocalInferenceHost.resolvePiiThreads("6", 8));
        assertEquals(8, AlphaLocalInferenceHost.resolvePiiThreads("32", 8));
        assertEquals(1, AlphaLocalInferenceHost.resolvePiiThreads("0", 8));

        String[] unpacked = AlphaLocalInferenceHost.parseNativePiiBatchEnvelope(
            "{\"ok\":true,\"results\":[{\"routed\":false,\"spans\":[]},{\"routed\":true,\"spans\":[{\"kind\":\"EMAIL\",\"value\":\"a@b.c\",\"startByte\":0,\"endByte\":5,\"score\":0.99}]}]}",
            2
        );
        assertNotNull(unpacked);
        assertEquals(2, unpacked.length);
        assertTrue(new JSONObject(unpacked[0]).getBoolean("ok"));
        assertFalse(new JSONObject(unpacked[0]).getBoolean("routed"));
        assertTrue(new JSONObject(unpacked[1]).getBoolean("ok"));
        assertEquals(1, new JSONObject(unpacked[1]).getJSONArray("spans").length());
        assertNull(AlphaLocalInferenceHost.parseNativePiiBatchEnvelope("{\"ok\":false,\"results\":[]}", 1));
        assertNull(AlphaLocalInferenceHost.parseNativePiiBatchEnvelope("{\"ok\":true,\"results\":[{\"routed\":false,\"spans\":[]}]}", 2));

        Path tempDir = Files.createTempDirectory("pii-batch-");
        Path socketPath = tempDir.resolve("pb.sock");
        Path detector = tempDir.resolve("nym-pii-multilingual-small.gguf");
        Files.write(detector, "fake-detector-gguf".getBytes(StandardCharsets.UTF_8));

        AlphaLocalModelManager manager = new AlphaLocalModelManager(
            tempDir.toFile(),
            () -> false,
            new AlphaLocalModelManager.DeviceMetricsProvider() {
                @Override public long totalRamMb() { return 8_192L; }
                @Override public long freeDiskMb() { return 100_000L; }
                @Override public long availableRamMb() { return 4_096L; }
            },
            (url, resumeFrom) -> { throw new IOException("Offline test"); }
        );
        AtomicInteger batchCalls = new AtomicInteger();
        AtomicInteger batchItems = new AtomicInteger();
        AlphaLocalInferenceHost.NativeLlmEngine engine = new AlphaLocalInferenceHost.NativeLlmEngine() {
            @Override public boolean isAvailable() { return true; }
            @Override public boolean isPiiAvailable() { return true; }
            @Override public long openContext(String bundleDir) { return 1L; }
            @Override public void closeContext(long contextHandle) {}
            @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) { return new int[] { 1 }; }
            @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) { return 2L; }
            @Override public void prefill(long streamHandle, int[] tokens) {}
            @Override public String nextStep(long streamHandle, int maxStepTokens) { return "{\"text\":\"ok\",\"done\":true,\"nout\":1}"; }
            @Override public void resetStream(long streamHandle) {}
            @Override public void closeStream(long streamHandle) {}
            @Override public long openPii(String detectorPath, String routerPathOrNull) { return 99L; }
            @Override public void closePii(long contextHandle) {}
            @Override public String scanPii(long contextHandle, byte[] utf8, float routeThreshold, float nerThreshold, boolean recallFirst) {
                return "{\"ok\":true,\"routed\":true,\"spans\":[]}";
            }
            @Override public String[] scanPiiBatch(long contextHandle, byte[][] utf8Batch, float routeThreshold, float nerThreshold, boolean recallFirst) {
                batchCalls.incrementAndGet();
                batchItems.addAndGet(utf8Batch.length);
                String[] out = new String[utf8Batch.length];
                for (int i = 0; i < utf8Batch.length; i++) {
                    String s = new String(utf8Batch[i], StandardCharsets.UTF_8);
                    int idx = s.indexOf("jane@example.org");
                    if (idx >= 0) {
                        int startByte = s.substring(0, idx).getBytes(StandardCharsets.UTF_8).length;
                        int endByte = startByte + "jane@example.org".getBytes(StandardCharsets.UTF_8).length;
                        out[i] = "{\"ok\":true,\"routed\":true,\"spans\":[{\"kind\":\"EMAIL\",\"value\":\"jane@example.org\",\"startByte\":"
                            + startByte + ",\"endByte\":" + endByte + ",\"score\":0.99}]}";
                    } else {
                        out[i] = "{\"ok\":true,\"routed\":true,\"spans\":[]}";
                    }
                }
                return out;
            }
        };

        AlphaLocalInferenceHost host = new AlphaLocalInferenceHost(socketPath, manager, engine, hostUnixSocketServerFactory(), 0L);
        host.start();
        try {
            JSONObject firstBatch = firstFrame(socketPath, new JSONObject()
                .put("id", "b1")
                .put("op", "scanPiiBatch")
                .put("file", detector.toString())
                .put("mode", "recall_first")
                .put("texts", new JSONArray(Arrays.asList("Email jane@example.org", "Plain text"))));
            assertTrue(firstBatch.getBoolean("ok"));
            JSONArray firstResults = firstBatch.getJSONArray("results");
            assertEquals(2, firstResults.length());
            assertEquals(1, firstResults.getJSONObject(0).getJSONArray("spans").length());
            assertFalse(firstResults.getJSONObject(0).getBoolean("cached"));
            assertEquals(0, firstResults.getJSONObject(1).getJSONArray("spans").length());
            assertEquals(1, batchCalls.get());
            assertEquals(2, batchItems.get());

            JSONObject secondBatch = firstFrame(socketPath, new JSONObject()
                .put("id", "b2")
                .put("op", "scanPiiBatch")
                .put("mode", "recall_first")
                .put("texts", new JSONArray(Arrays.asList("Plain text", "Contact jane@example.org now", "Email jane@example.org"))));
            assertTrue(secondBatch.getBoolean("ok"));
            JSONArray secondResults = secondBatch.getJSONArray("results");
            assertEquals(3, secondResults.length());
            assertTrue(secondResults.getJSONObject(0).getBoolean("cached"));
            assertFalse(secondResults.getJSONObject(1).getBoolean("cached"));
            assertEquals(1, secondResults.getJSONObject(1).getJSONArray("spans").length());
            assertTrue(secondResults.getJSONObject(2).getBoolean("cached"));
            assertEquals(2, batchCalls.get());
            assertEquals(3, batchItems.get());
        } finally {
            host.stop();
        }
    }

    private static JSONObject findCatalogModel(JSONArray models, String modelId) throws Exception {
        for (int i = 0; i < models.length(); i++) {
            JSONObject item = models.getJSONObject(i);
            if (modelId.equals(item.getString("id"))) {
                return item;
            }
        }
        fail("Model missing from catalog: " + modelId);
        return null;
    }

    private static void awaitAtomicCountAtLeast(AtomicInteger counter, int target) throws InterruptedException {
        long deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadlineNs) {
            if (counter.get() >= target) {
                return;
            }
            Thread.sleep(10L);
        }
        fail("Timed out waiting for counter to reach " + target + " (actual=" + counter.get() + ")");
    }

    private static void awaitThreadWaiting(AtomicReference<Thread> ref) throws InterruptedException {
        long deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadlineNs) {
            Thread thread = ref.get();
            if (thread != null && thread.getState() == Thread.State.WAITING) {
                return;
            }
            Thread.sleep(5L);
        }
        fail("Timed out waiting for queued generation thread to enter WAITING state");
    }

    private static void createSparseFile(Path path, long sizeBytes) throws IOException {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(path.toFile(), "rw")) {
            raf.setLength(sizeBytes);
        }
    }

    private static AlphaLocalInferenceHost.SocketServerFactory hostUnixSocketServerFactory() {
        return path -> {
            try {
                ProtocolFamily unix = unixProtocolFamily();
                SocketAddress address = unixDomainSocketAddress(path);
                Method openServer = ServerSocketChannel.class.getMethod("open", ProtocolFamily.class);
                ServerSocketChannel server = (ServerSocketChannel) openServer.invoke(null, unix);
                server.bind(address);
                return new AlphaLocalInferenceHost.SocketServer() {
                    @Override public AlphaLocalInferenceHost.ClientConnection accept() throws IOException {
                        SocketChannel client = server.accept();
                        return new AlphaLocalInferenceHost.ClientConnection() {
                            @Override public InputStream inputStream() {
                                return Channels.newInputStream(client);
                            }
                            @Override public OutputStream outputStream() {
                                return Channels.newOutputStream(client);
                            }
                            @Override public void close() throws IOException {
                                client.close();
                            }
                        };
                    }

                    @Override public void close() throws IOException {
                        server.close();
                    }
                };
            } catch (ReflectiveOperationException e) {
                throw new IOException("Host JDK Unix domain sockets unavailable", e);
            }
        };
    }

    private static JSONObject firstFrame(Path socketPath, JSONObject request) throws Exception {
        try (SocketChannel client = openHostUnixClient(socketPath)) {
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(client), StandardCharsets.UTF_8));
            BufferedReader in = new BufferedReader(new InputStreamReader(Channels.newInputStream(client), StandardCharsets.UTF_8));
            out.write(request.toString());
            out.write('\n');
            out.flush();
            return new JSONObject(in.readLine());
        }
    }

    private static SocketChannel openHostUnixClient(Path path) throws IOException {
        try {
            ProtocolFamily unix = unixProtocolFamily();
            SocketAddress address = unixDomainSocketAddress(path);
            Method openClient = SocketChannel.class.getMethod("open", ProtocolFamily.class);
            SocketChannel client = (SocketChannel) openClient.invoke(null, unix);
            client.connect(address);
            return client;
        } catch (ReflectiveOperationException e) {
            throw new IOException("Host JDK Unix domain sockets unavailable", e);
        }
    }

    private static ProtocolFamily unixProtocolFamily() throws ReflectiveOperationException {
        Class<?> familyEnum = Class.forName("java.net.StandardProtocolFamily");
        return (ProtocolFamily) familyEnum.getField("UNIX").get(null);
    }

    private static SocketAddress unixDomainSocketAddress(Path path) throws ReflectiveOperationException {
        Class<?> addrClass = Class.forName("java.net.UnixDomainSocketAddress");
        Method ofMethod = addrClass.getMethod("of", Path.class);
        return (SocketAddress) ofMethod.invoke(null, path);
    }

    private static String sha256(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] sum = md.digest(data);
        StringBuilder hex = new StringBuilder(sum.length * 2);
        for (byte b : sum) {
            hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return hex.toString();
    }
}

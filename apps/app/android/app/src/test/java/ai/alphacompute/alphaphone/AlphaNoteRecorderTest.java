package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import java.io.File;
import java.nio.file.Files;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaNoteRecorderTest {
    // spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off"
    @Test
    public void aRecordingCutOffBeforeItsFirstSegmentLeavesNothingAndANewOneStarts() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File session = new File(context.getNoBackupFilesDir(), "note-recording/11111111-2222-3333-4444-555555555555");
        assertTrue(session.mkdirs());
        Files.write(new File(session, "segments.json").toPath(), "{\"segments\":[],\"canonicalSavePending\":false}".getBytes());
        Files.write(new File(session, "00000.m4a").toPath(), new byte[] {0, 0, 0, 24});

        AlphaNoteRecorder recorder = ReflectionHelpers.callConstructor(
            AlphaNoteRecorder.class, ClassParameter.from(Context.class, context));

        assertEquals("idle", recorder.status().getString("state"));
        assertFalse(session.exists());
        assertEquals("recording", recorder.start("a".repeat(64), "").getString("state"));
        recorder.discard();
    }
}

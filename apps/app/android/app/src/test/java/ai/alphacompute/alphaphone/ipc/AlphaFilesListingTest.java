package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class AlphaFilesListingTest {
    @Test public void onlyASettledLocalStorageListingCanRefreshAReview() {
        String pkg = "ai.alphacompute.native.files";
        String frame = "{\"screen\":\"browse\",\"meta\":{\"section\":\"browse\"}}";
        assertTrue(AlphaContextRegistryService.isFilesListing(pkg, "files", frame, false));
        assertFalse(AlphaContextRegistryService.isFilesListing(pkg, "files", frame, true));
        assertFalse(AlphaContextRegistryService.isFilesListing(pkg, "drive", frame, false));
        assertFalse(AlphaContextRegistryService.isFilesListing("other", "files", frame, false));
        assertFalse(AlphaContextRegistryService.isFilesListing(pkg, "files", "{\"screen\":\"browse\"}", false));
        assertFalse(AlphaContextRegistryService.isFilesListing(pkg, "files", "{\"screen\":\"tools\"}", false));
        assertFalse(AlphaContextRegistryService.isFilesListing(pkg, "files", "invalid", false));
    }
}

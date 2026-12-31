package com.ayushserver.studio;

import com.phlox.simpleserver.utils.FolderSourcePolicy;
import org.junit.Test;
import static org.junit.Assert.*;

public class FolderSourcePolicyTest {
    @Test public void blocksGoogleDriveAuthoritiesAndProviderPackage() {
        assertTrue(FolderSourcePolicy.isGoogleDriveProvider("com.google.android.apps.docs.storage", null));
        assertTrue(FolderSourcePolicy.isGoogleDriveProvider("10@com.google.android.apps.docs.storage", null));
        assertTrue(FolderSourcePolicy.isGoogleDriveProvider("some.other.authority", "com.google.android.apps.docs"));
        assertTrue(FolderSourcePolicy.isGoogleDriveProvider("COM.GOOGLE.ANDROID.APPS.DOCS.STORAGE", null));
    }
    @Test public void preservesLocalAndOtherFileProviders() {
        assertFalse(FolderSourcePolicy.isGoogleDriveProvider("com.android.externalstorage.documents", "com.android.externalstorage"));
        assertFalse(FolderSourcePolicy.isGoogleDriveProvider("com.android.providers.downloads.documents", "com.android.providers.downloads"));
        assertFalse(FolderSourcePolicy.isGoogleDriveProvider("com.android.providers.media.documents", null));
        assertFalse(FolderSourcePolicy.isGoogleDriveProvider("com.example.localusb.documents", "com.example.localusb"));
        assertFalse(FolderSourcePolicy.isGoogleDriveProvider("com.google.android.apps.docsfake", null));
        assertFalse(FolderSourcePolicy.isGoogleDriveProvider(null, null));
    }
}

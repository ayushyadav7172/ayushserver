package com.phlox.simpleserver.utils;

import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import java.util.Locale;

/** Android owns the picker UI. Independently refuse Drive-backed folder URIs. */
public final class FolderSourcePolicy {
    private static final String DRIVE_PACKAGE = "com.google.android.apps.docs";
    private FolderSourcePolicy() {}

    public static boolean isGoogleDriveProvider(String authority, String providerPackage) {
        return matchesDrive(authority) || matchesDrive(providerPackage);
    }

    private static boolean matchesDrive(String value) {
        if (value == null) return false;
        String normalized = value.substring(value.lastIndexOf('@') + 1).toLowerCase(Locale.ROOT);
        return normalized.equals(DRIVE_PACKAGE) || normalized.startsWith(DRIVE_PACKAGE + ".");
    }

    /** Drop only old Drive grants; grants for local folders remain unchanged. */
    public static void releaseDrivePermissions(Context context) {
        try {
            for (UriPermission grant : context.getContentResolver().getPersistedUriPermissions()) {
                if (!isGoogleDrive(context, grant.getUri())) continue;
                int flags = (grant.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
                        | (grant.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0);
                if (flags != 0) {
                    try {
                        context.getContentResolver().releasePersistableUriPermission(grant.getUri(), flags);
                    } catch (SecurityException ignored) {
                        // Permission may already have been revoked.
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Retain the picker rejection and root migration even on OEM resolver errors.
        }
    }

    public static boolean isGoogleDrive(Context context, Uri uri) {
        if (uri == null || !"content".equalsIgnoreCase(uri.getScheme())) return false;
        String authority = uri.getAuthority();
        if (isGoogleDriveProvider(authority, null)) return true;
        if (authority == null) return false;
        try {
            ProviderInfo provider = context.getPackageManager().resolveContentProvider(authority, 0);
            return provider != null && isGoogleDriveProvider(authority, provider.packageName);
        } catch (RuntimeException e) {
            return false;
        }
    }
}

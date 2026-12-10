package com.bydwatch.companion.data;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** The installer package decides whether Android Auto can believe the app came from Play. */
public class InstallAttributionTest {

    @Test
    public void thePlayStoreInstallerIsAttributed() {
        assertEquals(InstallAttribution.State.ATTRIBUTED,
                InstallAttribution.fromInstallerPackage("com.android.vending"));
    }

    @Test
    public void anyOtherInstallerIsNotAttributed() {
        assertEquals(InstallAttribution.State.NOT_ATTRIBUTED,
                InstallAttribution.fromInstallerPackage("com.kinginstaller.app"));
        assertEquals(InstallAttribution.State.NOT_ATTRIBUTED,
                InstallAttribution.fromInstallerPackage("com.android.packageinstaller"));
    }

    @Test
    public void aMissingInstallerIsUnknownNeverAFailure() {
        assertEquals(InstallAttribution.State.UNKNOWN,
                InstallAttribution.fromInstallerPackage(null));
    }
}

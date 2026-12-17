package io.cryptolens;

import io.cryptolens.methods.Helpers;
import io.cryptolens.models.ActivatedMachine;
import io.cryptolens.models.LicenseKey;
import java.util.Arrays;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MachineValidationTest {
    private static ActivatedMachine machine(String code, long expires) {
        ActivatedMachine machine = new ActivatedMachine();
        machine.Mid = code;
        machine.FloatingExpires = expires;
        return machine;
    }

    private static LicenseKey license(ActivatedMachine... machines) {
        LicenseKey license = new LicenseKey();
        license.ActivatedMachines = Arrays.asList(machines);
        return license;
    }

    @Test
    public void ignoresMissingEntriesAndPreservesNodeLockedChecks() {
        LicenseKey license = license(null, machine(null, 0), machine("device", 0));
        assertTrue(Helpers.IsOnRightMachine(license, "device"));
        assertFalse(Helpers.IsOnRightMachine(license, "other"));
        assertFalse(Helpers.IsOnRightMachine(license, "device", true));
        assertFalse(Helpers.IsOnRightMachine(new LicenseKey(), "device"));
    }

    @Test
    public void requiresAnUnexpiredMatchingFloatingLease() {
        long now = System.currentTimeMillis() / 1000L;
        LicenseKey expired = license(machine("floating:device", now - 1), machine("floating:device", now),
                machine("floating:device", 0), machine("floating:other", now + 300));
        assertFalse(Helpers.IsOnRightMachine(expired, "device", true, true));

        LicenseKey active = license(null, machine(null, 0), machine("floating:device", now - 1),
                machine("floating:device", now + 300));
        assertTrue(Helpers.IsOnRightMachine(active, "device", true));
        assertFalse(Helpers.IsOnRightMachine(active, "device"));
        assertFalse(Helpers.IsOnRightMachine(license(machine("unrelateddevice", now + 300)), "device", true));
    }

    @Test
    public void checksOverdraftPermissionAndExpiration() {
        long now = System.currentTimeMillis() / 1000L;
        LicenseKey active = license(machine("floating-overdraft:device", now + 300));
        assertFalse(Helpers.IsOnRightMachine(active, "device", true, false));
        assertTrue(Helpers.IsOnRightMachine(active, "device", true, true));
        LicenseKey expired = license(machine("floating-overdraft:device", now - 1));
        assertFalse(Helpers.IsOnRightMachine(expired, "device", true, true));
    }
}

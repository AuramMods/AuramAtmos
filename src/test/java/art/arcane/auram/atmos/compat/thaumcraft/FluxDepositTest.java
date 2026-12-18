package art.arcane.auram.atmos.compat.thaumcraft;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FluxDepositTest {
    @Test
    public void depositedFluxDoesNotBecomeASourceAfterReloadAndClearsWithoutTakingNativeFlux() {
        var deposit = new FluxDeposit();
        assertTrue(deposit.update(1f, 4f));
        assertEquals(3f, deposit.amount(), 0f);
        assertFalse(deposit.update(deposit.nativeFlux(4f), 4f));

        var reloaded = new FluxDeposit();
        reloaded.deserializeNBT(deposit.serializeNBT());
        assertEquals(1f, reloaded.nativeFlux(4f), 0f);
        assertEquals(0f, reloaded.nativeFlux(0.5f), 0f);
        assertTrue(reloaded.update(reloaded.nativeFlux(4f), 0f));
        assertEquals(0f, reloaded.amount(), 0f);
        assertEquals(1f, reloaded.nativeFlux(1f), 0f);
    }
}

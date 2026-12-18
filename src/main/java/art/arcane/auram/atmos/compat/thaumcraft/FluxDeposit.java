package art.arcane.auram.atmos.compat.thaumcraft;

import art.arcane.auram.atmos.AuramAtmos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.FloatTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.common.capabilities.AutoRegisterCapability;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.CapabilityManager;
import net.minecraftforge.common.capabilities.CapabilityToken;
import net.minecraftforge.common.capabilities.ICapabilitySerializable;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;

@AutoRegisterCapability
@Mod.EventBusSubscriber(modid = AuramAtmos.MODID)
public final class FluxDeposit implements ICapabilitySerializable<FloatTag> {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(AuramAtmos.NAMESPACE, "flux_deposit");

    private final LazyOptional<FluxDeposit> handle = LazyOptional.of(() -> this);
    private float amount;

    private static final class Registration {
        private static final Capability<FluxDeposit> TYPE = CapabilityManager.get(new CapabilityToken<>() {});
    }

    static Capability<FluxDeposit> capability() {
        return Registration.TYPE;
    }

    @SubscribeEvent
    public static void attach(AttachCapabilitiesEvent<LevelChunk> event) {
        if (!(event.getObject().getLevel() instanceof ServerLevel) || !ModList.get().isLoaded("thaumaturge")) return;
        var deposit = new FluxDeposit();
        event.addCapability(ID, deposit);
        event.addListener(deposit.handle::invalidate);
    }

    float nativeFlux(float total) {
        return Math.max(0f, total - amount);
    }

    boolean update(float nativeFlux, float floor) {
        float added = Math.max(0f, floor - nativeFlux);
        if (added == amount) return false;
        amount = added;
        return true;
    }

    float amount() {
        return amount;
    }

    @Override
    public <T> LazyOptional<T> getCapability(Capability<T> cap, Direction side) {
        return capability().orEmpty(cap, handle);
    }

    @Override
    public FloatTag serializeNBT() {
        return FloatTag.valueOf(amount);
    }

    @Override
    public void deserializeNBT(FloatTag tag) {
        amount = tag.getAsFloat();
    }
}

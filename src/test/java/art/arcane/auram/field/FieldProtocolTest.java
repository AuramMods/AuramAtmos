package art.arcane.auram.field;

import art.arcane.auram.rf.RfFlow;
import art.arcane.auram.rf.RfState;
import art.arcane.auram.vapor.VaporNetwork;
import art.arcane.auram.vapor.VaporState;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class FieldProtocolTest {
    @Test
    public void revisionsFollowOnlyTheSubscriptionsThatChanged() {
        var interest = new FieldNetwork.Interest(0, 0, 0, 0).update(FieldNetwork.RF | FieldNetwork.VAPOR);
        assertEquals(new FieldNetwork.Interest(3, 1, 1, 0), interest);
        assertEquals(interest, interest.update(interest.effects()));
        var changed = interest.update(FieldNetwork.LIGHT | FieldNetwork.VAPOR);
        assertEquals(new FieldNetwork.Interest(5, 1, 2, 1), changed);
        assertEquals(new FieldNetwork.Interest(0, 2, 2, 2), changed.update(0));
    }

    @Test
    public void consecutivePortalFramesPreserveRegionAndChanges() {
        var dimension = ResourceLocation.fromNamespaceAndPath("minecraft", "the_nether");
        var anchor = new BlockPos(-1025, 44, 63);
        var region = PortalFieldNetwork.Region.at(dimension, anchor);
        var edge = new RfFlow.Edge(anchor.asLong(), 2);
        var rf = new PortalFieldNetwork.RfFrame(region.section(), new RfState(dimension, true,
                List.of(new RfFlow.Sample(edge, 1L << 34, 21)), List.of(new RfFlow.Edge(anchor.above().asLong(), 1))));
        var vapor = new PortalFieldNetwork.VaporFrame(region.section(), new VaporState(dimension, false,
                List.of(), List.of(new ClientFieldSources.Key(ResourceLocation.fromNamespaceAndPath("auram", "vent"), anchor)),
                List.of(new VaporNetwork.Pulse(anchor.above(), 0.4f, 2))));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            rf.write(buffer);
            vapor.write(buffer);
            var decodedRf = PortalFieldNetwork.RfFrame.read(buffer);
            var decodedVapor = PortalFieldNetwork.VaporFrame.read(buffer);
            assertEquals(rf, decodedRf);
            assertEquals(vapor, decodedVapor);
            assertEquals(region, decodedRf.region());
            assertEquals(region, decodedVapor.region());
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }
}

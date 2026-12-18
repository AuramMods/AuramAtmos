package art.arcane.auram.atmos;

import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class NetworkRegistrationTest {
    @Test
    public void registersEachChannelOnceInLegacyOrder() throws IOException {
        assertEquals("auram", AuramAtmos.NAMESPACE);
        assertEquals(List.of("vapor/VaporNetwork", "wind/WindNetwork", "light/LightNetwork", "rf/RfNetwork",
                        "field/FieldNetwork", "field/PortalFieldNetwork", "weather/WeatherNetwork"),
                registrations("atmos/AuramAtmos", "<init>"));
        assertEquals(List.of("weather/StormFlashNetwork"), registrations("weather/WeatherNetwork", "register"));
    }

    private static List<String> registrations(String owner, String method) throws IOException {
        var calls = new ArrayList<String>();
        var node = new ClassNode();
        try (var stream = AuramAtmos.class.getResourceAsStream("/art/arcane/auram/" + owner + ".class")) {
            new ClassReader(stream).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        for (var candidate : node.methods) {
            if (!candidate.name.equals(method)) continue;
            for (var instruction : candidate.instructions) {
                if (instruction instanceof MethodInsnNode call && call.name.equals("register") && call.owner.endsWith("Network")) {
                    calls.add(call.owner.substring("art/arcane/auram/".length()));
                }
            }
        }
        return calls;
    }
}

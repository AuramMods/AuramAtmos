package art.arcane.auram.weather;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

public final class WeatherCommands {
    private static final int DEFAULT_RADIUS = 5;
    private static final int DEFAULT_DURATION = 45;
    private static final SimpleCommandExceptionType UNAVAILABLE =
            new SimpleCommandExceptionType(Component.literal("Local weather is unavailable or has too many active modifiers."));
    private static final SimpleCommandExceptionType WEATHER_DISABLED =
            new SimpleCommandExceptionType(Component.literal("Local weather is unavailable or disabled."));
    private static final SimpleCommandExceptionType CLIENT_REQUIRED =
            new SimpleCommandExceptionType(Component.literal("Personal shader weather requires AuramAtmos on the client."));

    private static final SimpleCommandExceptionType DUST_WEATHER =
            new SimpleCommandExceptionType(Component.literal("Dust storms respond to pressure and wind, not humidity or precipitation."));

    private enum Field {
        HUMIDITY, PRESSURE, PRECIPITATION, WIND
    }

    private WeatherCommands() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var affect = literal("affect")
                .requires(source -> source.hasPermission(2))
                .then(literal("humidity").then(withRange(argument("change", FloatArgumentType.floatArg(-100, 100)), Field.HUMIDITY)))
                .then(literal("pressure").then(withRange(argument("change", FloatArgumentType.floatArg(-100, 100)), Field.PRESSURE)))
                .then(literal("precipitation").then(withRange(argument("change", FloatArgumentType.floatArg(-100, 100)),
                        Field.PRECIPITATION)))
                .then(literal("wind").then(argument("x", FloatArgumentType.floatArg(-100, 100))
                        .then(withRange(argument("z", FloatArgumentType.floatArg(-100, 100)), Field.WIND))))
                .then(literal("reset").executes(context -> {
                    var source = context.getSource();
                    int count = OverworldWeather.clearAnomalies(source.getPlayerOrException());
                    source.sendSuccess(() -> Component.literal("Removed " + count + " weather modifiers."), false);
                    return count;
                }));

        dispatcher.register(literal("weather")
                .then(literal("clear").executes(context -> shader(context, true)))
                .then(literal("resume").executes(context -> shader(context, false)))
                .then(literal("speed").requires(source -> source.hasPermission(2))
                        .then(argument("multiplier", FloatArgumentType.floatArg(1, 10))
                                .then(argument("seconds", IntegerArgumentType.integer(1))
                                        .executes(WeatherCommands::speed))))
                .then(affect));
    }

    private static <T extends ArgumentBuilder<CommandSourceStack, T>> T withRange(T node, Field field) {
        return node.executes(context -> apply(context, field, DEFAULT_RADIUS, DEFAULT_DURATION))
                .then(argument("radius", IntegerArgumentType.integer(0, 256))
                        .executes(context -> apply(context, field, IntegerArgumentType.getInteger(context, "radius"),
                                DEFAULT_DURATION))
                        .then(argument("seconds", IntegerArgumentType.integer(1, 3600))
                                .executes(context -> apply(context, field, IntegerArgumentType.getInteger(context, "radius"),
                                        IntegerArgumentType.getInteger(context, "seconds")))));
    }

    private static int apply(CommandContext<CommandSourceStack> context, Field field, int radius, int seconds)
            throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrException();
        if (WeatherNetwork.isDustDimension(player.serverLevel().dimension())
                && (field == Field.HUMIDITY || field == Field.PRECIPITATION)) throw DUST_WEATHER.create();
        var chunk = player.chunkPosition();
        float change = field == Field.WIND ? 0 : FloatArgumentType.getFloat(context, "change") / 100f;
        float windX = field == Field.WIND ? FloatArgumentType.getFloat(context, "x") / 100f : 0;
        float windZ = field == Field.WIND ? FloatArgumentType.getFloat(context, "z") / 100f : 0;
        float humidity = field == Field.HUMIDITY || field == Field.PRECIPITATION ? change : 0;
        float pressure = field == Field.PRECIPITATION ? -change : field == Field.PRESSURE ? change : 0;
        var anomaly = new WeatherAnomaly(chunk.x, chunk.z, radius, player.serverLevel().getGameTime() + seconds * 20L,
                humidity, pressure, windX, windZ);
        if (!OverworldWeather.addAnomaly(player, anomaly)) {
            throw UNAVAILABLE.create();
        }
        source.sendSuccess(() -> Component.literal("Weather modifier centered at chunk " + chunk.x + ", " + chunk.z
                + " with radius " + radius + " for " + seconds + " seconds."), false);
        return 1;
    }

    private static int speed(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        float multiplier = FloatArgumentType.getFloat(context, "multiplier");
        int seconds = IntegerArgumentType.getInteger(context, "seconds");
        if (!OverworldWeather.setSpeed(source.getLevel(), multiplier, seconds)) {
            throw WEATHER_DISABLED.create();
        }
        source.sendSuccess(() -> Component.literal(multiplier == 1 ? "Restored normal weather speed."
                : "Local weather is running at " + multiplier + "x for " + seconds + " seconds."), true);
        return 1;
    }

    private static int shader(CommandContext<CommandSourceStack> context, boolean clear) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrException();
        if (!WeatherNetwork.supported(player)) {
            throw CLIENT_REQUIRED.create();
        }
        WeatherNetwork.override(player, clear);
        source.sendSuccess(() -> Component.literal(clear ? "Weather shader effects are hidden for you."
                : "Weather shader effects are visible again."), false);
        return 1;
    }
}

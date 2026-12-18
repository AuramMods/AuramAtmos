package art.arcane.auram.weather.client;

import java.util.OptionalInt;

import static art.arcane.auram.weather.client.AtmosphereMix.smoothstep;

record WeatherShelter(float cover, double depth, float subtleGround, float heavyGround,
                      float heavyAir, float indoorRain) {
    private static final double ROOF_SAMPLE_RADIUS = 1.5;
    static final WeatherShelter UNAVAILABLE = new WeatherShelter(0f, 0d, 0f, 0f, 0f, 0f);

    @FunctionalInterface
    interface SurfaceHeight {
        OptionalInt at(int blockX, int blockZ);
    }

    static WeatherShelter sample(double blockX, double blockZ, double feet, double eye, SurfaceHeight surface) {
        double weight = 0d;
        double roof = 0d;
        double depth = 0d;
        double subtleGround = 0d;
        double heavyGround = 0d;
        double heavyAir = 0d;
        double indoorRain = 0d;
        for (int columnZ = (int) Math.floor(blockZ - ROOF_SAMPLE_RADIUS);
             columnZ < Math.ceil(blockZ + ROOF_SAMPLE_RADIUS); columnZ++) {
            double spanZ = overlap(blockZ, columnZ);
            for (int columnX = (int) Math.floor(blockX - ROOF_SAMPLE_RADIUS);
                 columnX < Math.ceil(blockX + ROOF_SAMPLE_RADIUS); columnX++) {
                var height = surface.at(columnX, columnZ);
                if (height.isEmpty()) continue;
                double area = spanZ * overlap(blockX, columnX);
                double footHeight = feet - height.getAsInt();
                double eyeHeight = eye - height.getAsInt();
                double open = area * smoothstep(eyeHeight + 0.5d);
                double covered = area - open;
                double airborne = open * smoothstep((footHeight - 5d) / 3d);

                weight += area;
                roof += covered;
                depth += covered * Math.max(0d, -eyeHeight);
                subtleGround += open * (1f - smoothstep((footHeight - 3d) / 2d));
                heavyGround += open - airborne;
                heavyAir += airborne;
                indoorRain += covered * (1f - smoothstep((-footHeight - 5d) / 2d));
            }
        }
        if (weight == 0d) return UNAVAILABLE;
        return new WeatherShelter((float) (roof / weight), roof == 0d ? 0d : depth / roof,
                (float) (subtleGround / weight), (float) (heavyGround / weight),
                (float) (heavyAir / weight), (float) (indoorRain / weight));
    }

    private static double overlap(double center, int column) {
        return Math.min(center + ROOF_SAMPLE_RADIUS, column + 1d) - Math.max(center - ROOF_SAMPLE_RADIUS, column);
    }
}

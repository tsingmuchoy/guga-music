package com.guga.music;

/** Screen-space transmission through a shallow, rounded dielectric. */
final class GlassOptics {
    private GlassOptics() {}

    // Snell: air -> glass at the sloped face. tan(theta_i) is the surface slope.
    // Lateral travel at unit optical depth = tan(theta_i - theta_t).
    // The small real RGB index differences are magnified for legibility at phone scale.
    static final String TRANSMISSION =
            "float rayTravel(float slope, float ior) {\n" +
            "  float t = slope * inversesqrt(ior * ior + (ior * ior - 1.0) * slope * slope);\n" +
            "  return (slope - t) / (1.0 + slope * t);\n" +
            "}\n" +
            "float3 lensTravel(float slope, float depth) {\n" +
            "  float g = rayTravel(slope, 1.5185);\n" +
            "  float r = rayTravel(slope, 1.5143);\n" +
            "  float b = rayTravel(slope, 1.5224);\n" +
            "  return depth * (g + 12.0 * float3(r - g, 0.0, b - g));\n" +
            "}\n";
}

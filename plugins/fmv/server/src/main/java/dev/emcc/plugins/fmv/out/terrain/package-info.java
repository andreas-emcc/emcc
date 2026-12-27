/**
 * The output link's ground (brief section 14, function 51; ADR-0070 point 9): grids of heights from
 * the {@code terrain} plugin's server service {@code terrain.heights}, on {@code fmv}'s own two fixed
 * grids. The worker plans and asks ({@link dev.emcc.plugins.fmv.out.terrain.GroundPlan}); the
 * compute task parses each answer into its own {@link dev.emcc.plugins.fmv.out.terrain.Terrain}.
 * Without the service the ground is flat at 0 m (O5).
 */
@NullMarked
package dev.emcc.plugins.fmv.out.terrain;

import org.jspecify.annotations.NullMarked;

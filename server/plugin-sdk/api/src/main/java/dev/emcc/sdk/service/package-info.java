/**
 * SDK 1.14.0 (CR-0067; ADR-0071): server services between plugins. One plugin's server part serves
 * a declared service, a request with one answer; other plugins' server parts ask it with a timeout
 * and watch whether it is up. Both sides declare it in the manifest's {@code serverServices}, and
 * ECore checks every request and answer against the provider's schemas and sizes. Web parts never
 * see a server service.
 *
 * <pre>{@code
 * // the provider (its manifest provides "heights")
 * context.services().serve("heights", heightsWorker, HeightsMsg.Call::new);
 *
 * // an asker (its manifest uses "terrain.heights")
 * context.services().watch("terrain.heights", self, GroundMsg.TerrainState::new);
 * context.services().ask("terrain.heights", ServiceData.of(box), Duration.ofSeconds(2), self, GroundMsg.Heights::new);
 * }</pre>
 */
@NullMarked
package dev.emcc.sdk.service;

import org.jspecify.annotations.NullMarked;

package org.p8.dolby;

import android.os.Bundle;

/**
 * Control interface exposed by the persistent org.p8.dolby background process.
 *
 * <p>State bundles exchanged through {@link #applyState(Bundle)} and returned by
 * {@link #getState()} use simple keys:
 * <ul>
 *   <li>{@code engine_open} (boolean, getState only) - whether the DAP AudioEffect is open</li>
 *   <li>{@code initialized} (boolean)</li>
 *   <li>{@code master} (boolean)</li>
 *   <li>{@code profile} (int, 0..4)</li>
 *   <li>{@code dialog} (boolean)</li>
 *   <li>{@code dialog_amount} (int, 0..16)</li>
 *   <li>{@code bass} (boolean)</li>
 *   <li>{@code surround} (boolean)</li>
 *   <li>{@code leveler} (boolean)</li>
 *   <li>{@code geq} (boolean)</li>
 *   <li>{@code geq_preset} (int, 0..4)</li>
 *   <li>{@code geq_bands} (int[20], gains in 1/16 dB, -480..480)</li>
 * </ul>
 */
interface IDolbyControl {
    Bundle getState();
    boolean applyState(in Bundle state);
    boolean isEngineOpen();
}

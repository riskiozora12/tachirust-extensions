package eu.kanade.tachiyomi.extension.all.naishotr

import eu.kanade.tachiyomi.multisrc.naisho.NaishoSource

/** Naisho (all): dedicated Livewire parser lib-multisrc/naisho
 * since 28 Dec 2026 (generic engine false-positived the
 * Cloudflare JSD beacon and cannot parse lazy Livewire cards).
 * Own icon. */
class Naisho : NaishoSource()

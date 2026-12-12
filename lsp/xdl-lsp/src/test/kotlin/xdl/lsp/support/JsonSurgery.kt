package xdl.lsp.support

import xdl.json.Json

/**
 * This object with the value of [key] replaced, at the place of [key] in the order of the fields. The result stands
 * for a sidecar that another writer wrote, an older or a later one, whose fields keep that writer's order.
 */
internal fun Json.Obj.replacing(key: String, value: Json): Json.Obj =
    Json.Obj(entries.map { if (it.first == key) key to value else it })

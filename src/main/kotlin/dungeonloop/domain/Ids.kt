package dungeonloop.domain

/** Identifiers are value objects: a LocationId can never be passed where an ItemId is expected. */
@JvmInline
value class LocationId(val value: String) {
    override fun toString() = value
}

@JvmInline
value class ItemId(val value: String) {
    override fun toString() = value
}

@JvmInline
value class NpcId(val value: String) {
    override fun toString() = value
}

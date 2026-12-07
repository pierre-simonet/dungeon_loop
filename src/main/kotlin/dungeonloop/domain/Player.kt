package dungeonloop.domain

data class Player(
    val location: LocationId,
    val hp: Int,
    val maxHp: Int,
    val inventory: Set<ItemId> = emptySet(),
) {
    val isDead: Boolean get() = hp <= 0
}

package hearth.android.app.entry

import hearth.android.feature.chat.ANIMAL_ICONS

/**
 * The three grids of the Entry Code, 24 pictures each. A pick is stored by its stable NAME (`tiger`, `fire-truck`, `pizza`),
 * never a glyph: the phone's emoji art differs from maker to maker, the name does not. Animals are the drawings of the chat
 * grid (the same on every device); cars and foods are emoji the phone draws.
 */
object EntryPictures {
    /** The 24 animals' names, in the order the chat grid's drawings are kept. */
    val ANIMALS: List<String> = ANIMAL_ICONS.keys.toList()

    /** Cars and things that go: name to the glyph the phone draws. */
    val CARS: List<Pair<String, String>> = listOf(
        "car" to "🚗",
        "taxi" to "🚕",
        "suv" to "🚙",
        "bus" to "🚌",
        "race-car" to "🏎️",
        "police-car" to "🚓",
        "ambulance" to "🚑",
        "fire-truck" to "🚒",
        "delivery-truck" to "🚚",
        "tractor" to "🚜",
        "scooter" to "🛵",
        "motorcycle" to "🏍️",
        "bicycle" to "🚲",
        "kick-scooter" to "🛴",
        "skateboard" to "🛹",
        "train" to "🚂",
        "tram" to "🚊",
        "airplane" to "✈️",
        "helicopter" to "🚁",
        "rocket" to "🚀",
        "sailboat" to "⛵",
        "ship" to "🚢",
        "canoe" to "🛶",
        "speedboat" to "🚤",
    )

    val FOODS: List<Pair<String, String>> = listOf(
        "pizza" to "🍕",
        "hamburger" to "🍔",
        "fries" to "🍟",
        "hot-dog" to "🌭",
        "taco" to "🌮",
        "sushi" to "🍣",
        "cake" to "🍰",
        "ice-cream" to "🍦",
        "doughnut" to "🍩",
        "cookie" to "🍪",
        "popcorn" to "🍿",
        "apple" to "🍎",
        "banana" to "🍌",
        "grapes" to "🍇",
        "strawberry" to "🍓",
        "watermelon" to "🍉",
        "pineapple" to "🍍",
        "cherries" to "🍒",
        "carrot" to "🥕",
        "corn" to "🌽",
        "broccoli" to "🥦",
        "bread" to "🍞",
        "cheese" to "🧀",
        "pretzel" to "🥨",
    )

    fun names(kind: EntryKind): List<String> = when (kind) {
        EntryKind.ANIMALS -> ANIMALS
        EntryKind.CARS -> CARS.map { it.first }
        EntryKind.FOODS -> FOODS.map { it.first }
        EntryKind.TEXT -> emptyList()
    }

    /** The glyph of a car or food; null for an animal (drawn) or an unknown name. */
    fun glyph(kind: EntryKind, name: String): String? = when (kind) {
        EntryKind.CARS -> CARS.firstOrNull { it.first == name }?.second
        EntryKind.FOODS -> FOODS.firstOrNull { it.first == name }?.second
        else -> null
    }

    /** "fire-truck" -> "Fire truck": what TalkBack says and the "Show my picks" line shows. */
    fun label(name: String): String = name.replace('-', ' ').replaceFirstChar { it.uppercase() }
}

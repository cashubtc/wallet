package com.cashu.me.bitchat.crypto

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The four emojis two phones show the first time they pay each other
 * (docs/product/nearby-pairing.md). Both phones derive them from the Noise
 * handshake hash together with fresh per-session nonces exchanged via
 * commitment and reveal over the Noise channel.
 *
 * Derivation (must match on every platform):
 *
 * 1. Payer generates 32-byte `payerNonce` and commits in `SELECT`:
 *    `sasCommit = SHA-256(ASCII("cashu-nearby-sas-commit-v2") || handshakeHash || payerNonce || UTF-8(requestId))`
 * 2. Receiver locks `sasCommit` for the handshake, generates 32-byte `receiverNonce`,
 *    and sends it in `OFFER`.
 * 3. Payer reveals `payerNonce` in `VERIFY(STARTED)`; receiver verifies `sasCommit`.
 * 4. Both sides compute:
 *    `digest = SHA-256(ASCII("cashu-nearby-sas-v2") || handshakeHash || payerNonce || receiverNonce || UTF-8(requestId))`
 *    and take `EMOJIS[digest[0]], EMOJIS[digest[1]], EMOJIS[digest[2]], EMOJIS[digest[3]]`
 *    (each byte read unsigned 0-255, clockwise from the top).
 *
 * The list is part of the contract: 256 entries, order fixed, each a single
 * code point from Emoji 5.0 or older with emoji presentation by default, so
 * Android 8 and every iOS draw it without variation selectors. Labels are
 * spoken by screen readers and printed under each emoji. Change nothing
 * without changing every platform at once.
 */
object NearbyEmojiCode {

    data class Emoji(val glyph: String, val label: String)

    /** 256 entries. Index = one digest byte, read unsigned. */
    val EMOJIS: List<Emoji> = listOf(
        Emoji("🐶", "Dog"),
        Emoji("🐱", "Cat"),
        Emoji("🐭", "Mouse"),
        Emoji("🐹", "Hamster"),
        Emoji("🐰", "Rabbit"),
        Emoji("🦊", "Fox"),
        Emoji("🐻", "Bear"),
        Emoji("🐼", "Panda"),
        Emoji("🐨", "Koala"),
        Emoji("🐯", "Tiger"),
        Emoji("🦁", "Lion"),
        Emoji("🐮", "Cow"),
        Emoji("🐷", "Pig"),
        Emoji("🐸", "Frog"),
        Emoji("🐵", "Monkey"),
        Emoji("🐔", "Chicken"),
        Emoji("🐧", "Penguin"),
        Emoji("🐦", "Bird"),
        Emoji("🦆", "Duck"),
        Emoji("🦅", "Eagle"),
        Emoji("🦉", "Owl"),
        Emoji("🦇", "Bat"),
        Emoji("🐺", "Wolf"),
        Emoji("🐗", "Boar"),
        Emoji("🐴", "Horse"),
        Emoji("🦄", "Unicorn"),
        Emoji("🐝", "Bee"),
        Emoji("🐛", "Caterpillar"),
        Emoji("🦋", "Butterfly"),
        Emoji("🐌", "Snail"),
        Emoji("🐞", "Ladybug"),
        Emoji("🐜", "Ant"),
        Emoji("🦂", "Scorpion"),
        Emoji("🐢", "Turtle"),
        Emoji("🐍", "Snake"),
        Emoji("🦎", "Lizard"),
        Emoji("🦖", "Dinosaur"),
        Emoji("🐙", "Octopus"),
        Emoji("🦑", "Squid"),
        Emoji("🦐", "Shrimp"),
        Emoji("🦀", "Crab"),
        Emoji("🐠", "Fish"),
        Emoji("🐬", "Dolphin"),
        Emoji("🐳", "Whale"),
        Emoji("🦈", "Shark"),
        Emoji("🐊", "Crocodile"),
        Emoji("🐆", "Leopard"),
        Emoji("🦓", "Zebra"),
        Emoji("🦍", "Gorilla"),
        Emoji("🐘", "Elephant"),
        Emoji("🦏", "Rhino"),
        Emoji("🐪", "Camel"),
        Emoji("🦒", "Giraffe"),
        Emoji("🐑", "Sheep"),
        Emoji("🐐", "Goat"),
        Emoji("🦌", "Deer"),
        Emoji("🦔", "Hedgehog"),
        Emoji("🐉", "Dragon"),
        Emoji("🦃", "Turkey"),
        Emoji("🍎", "Apple"),
        Emoji("🍐", "Pear"),
        Emoji("🍊", "Orange"),
        Emoji("🍋", "Lemon"),
        Emoji("🍌", "Banana"),
        Emoji("🍉", "Watermelon"),
        Emoji("🍇", "Grapes"),
        Emoji("🍓", "Strawberry"),
        Emoji("🍒", "Cherries"),
        Emoji("🍍", "Pineapple"),
        Emoji("🥝", "Kiwi"),
        Emoji("🥥", "Coconut"),
        Emoji("🥑", "Avocado"),
        Emoji("🍆", "Eggplant"),
        Emoji("🥔", "Potato"),
        Emoji("🥕", "Carrot"),
        Emoji("🌽", "Corn"),
        Emoji("🥒", "Cucumber"),
        Emoji("🥦", "Broccoli"),
        Emoji("🍄", "Mushroom"),
        Emoji("🥜", "Peanuts"),
        Emoji("🍞", "Bread"),
        Emoji("🥐", "Croissant"),
        Emoji("🥖", "Baguette"),
        Emoji("🥨", "Pretzel"),
        Emoji("🥞", "Pancakes"),
        Emoji("🧀", "Cheese"),
        Emoji("🍗", "Drumstick"),
        Emoji("🥓", "Bacon"),
        Emoji("🍔", "Burger"),
        Emoji("🍟", "Fries"),
        Emoji("🍕", "Pizza"),
        Emoji("🌭", "Hotdog"),
        Emoji("🥪", "Sandwich"),
        Emoji("🌮", "Taco"),
        Emoji("🌯", "Burrito"),
        Emoji("🥚", "Egg"),
        Emoji("🥗", "Salad"),
        Emoji("🍿", "Popcorn"),
        Emoji("🍝", "Spaghetti"),
        Emoji("🍜", "Noodles"),
        Emoji("🍣", "Sushi"),
        Emoji("🍦", "Ice cream"),
        Emoji("🍩", "Donut"),
        Emoji("🍪", "Cookie"),
        Emoji("🎂", "Cake"),
        Emoji("🥧", "Pie"),
        Emoji("🍫", "Chocolate"),
        Emoji("🍬", "Candy"),
        Emoji("🍭", "Lollipop"),
        Emoji("🍯", "Honey"),
        Emoji("☕", "Coffee"),
        Emoji("🥛", "Milk"),
        Emoji("🍺", "Beer"),
        Emoji("🍷", "Wine"),
        Emoji("🥟", "Dumpling"),
        Emoji("🌞", "Sun"),
        Emoji("🌙", "Moon"),
        Emoji("⭐", "Star"),
        Emoji("⚡", "Lightning"),
        Emoji("🔥", "Fire"),
        Emoji("💧", "Drop"),
        Emoji("🌊", "Wave"),
        Emoji("🌈", "Rainbow"),
        Emoji("☔", "Umbrella"),
        Emoji("⛄", "Snowman"),
        Emoji("🌵", "Cactus"),
        Emoji("🌳", "Tree"),
        Emoji("🌴", "Palm"),
        Emoji("🍀", "Clover"),
        Emoji("🍁", "Leaf"),
        Emoji("🌻", "Sunflower"),
        Emoji("🌹", "Rose"),
        Emoji("🌷", "Tulip"),
        Emoji("🌸", "Blossom"),
        Emoji("🌍", "Globe"),
        Emoji("🌋", "Volcano"),
        Emoji("🗻", "Mountain"),
        Emoji("⛅", "Cloud"),
        Emoji("🌀", "Spiral"),
        Emoji("🎄", "Christmas tree"),
        Emoji("⚽", "Soccer"),
        Emoji("🏀", "Basketball"),
        Emoji("🏈", "Football"),
        Emoji("⚾", "Baseball"),
        Emoji("🎾", "Tennis"),
        Emoji("🏐", "Volleyball"),
        Emoji("🎱", "Billiards"),
        Emoji("🏓", "Ping pong"),
        Emoji("🥊", "Boxing"),
        Emoji("⛳", "Golf"),
        Emoji("🎣", "Fishing"),
        Emoji("🎿", "Ski"),
        Emoji("🛷", "Sled"),
        Emoji("🏆", "Trophy"),
        Emoji("🥇", "Medal"),
        Emoji("🎲", "Dice"),
        Emoji("🎮", "Controller"),
        Emoji("🎳", "Bowling"),
        Emoji("🎸", "Guitar"),
        Emoji("🎹", "Piano"),
        Emoji("🎺", "Trumpet"),
        Emoji("🎻", "Violin"),
        Emoji("🥁", "Drum"),
        Emoji("🎷", "Saxophone"),
        Emoji("🎤", "Microphone"),
        Emoji("🎧", "Headphones"),
        Emoji("🎨", "Paint"),
        Emoji("🎬", "Movie"),
        Emoji("🎪", "Circus"),
        Emoji("🎈", "Balloon"),
        Emoji("🎉", "Party"),
        Emoji("🎁", "Gift"),
        Emoji("🎃", "Pumpkin"),
        Emoji("👑", "Crown"),
        Emoji("🎩", "Top hat"),
        Emoji("👓", "Glasses"),
        Emoji("👟", "Sneaker"),
        Emoji("👢", "Boot"),
        Emoji("👜", "Handbag"),
        Emoji("🎒", "Backpack"),
        Emoji("💍", "Ring"),
        Emoji("💎", "Gem"),
        Emoji("🔑", "Key"),
        Emoji("🔒", "Lock"),
        Emoji("🔔", "Bell"),
        Emoji("🔦", "Flashlight"),
        Emoji("💡", "Light bulb"),
        Emoji("📷", "Camera"),
        Emoji("💻", "Laptop"),
        Emoji("⌚", "Watch"),
        Emoji("⏰", "Alarm clock"),
        Emoji("⌛", "Hourglass"),
        Emoji("📚", "Books"),
        Emoji("📌", "Pin"),
        Emoji("📎", "Paperclip"),
        Emoji("📦", "Box"),
        Emoji("📮", "Mailbox"),
        Emoji("🔨", "Hammer"),
        Emoji("🔧", "Wrench"),
        Emoji("🔬", "Microscope"),
        Emoji("🔭", "Telescope"),
        Emoji("📡", "Satellite dish"),
        Emoji("🚪", "Door"),
        Emoji("🛁", "Bathtub"),
        Emoji("🚿", "Shower"),
        Emoji("🏮", "Lantern"),
        Emoji("⚓", "Anchor"),
        Emoji("🗿", "Statue"),
        Emoji("🏰", "Castle"),
        Emoji("🏠", "House"),
        Emoji("⛺", "Tent"),
        Emoji("🎡", "Ferris wheel"),
        Emoji("🎢", "Roller coaster"),
        Emoji("🎠", "Carousel"),
        Emoji("⛲", "Fountain"),
        Emoji("🗼", "Tower"),
        Emoji("🌉", "Bridge"),
        Emoji("🚗", "Car"),
        Emoji("🚕", "Taxi"),
        Emoji("🚌", "Bus"),
        Emoji("🚑", "Ambulance"),
        Emoji("🚒", "Fire engine"),
        Emoji("🚜", "Tractor"),
        Emoji("🚲", "Bicycle"),
        Emoji("🛴", "Scooter"),
        Emoji("🚂", "Train"),
        Emoji("🚁", "Helicopter"),
        Emoji("🚀", "Rocket"),
        Emoji("🛸", "UFO"),
        Emoji("⛵", "Sailboat"),
        Emoji("🛶", "Canoe"),
        Emoji("🚢", "Ship"),
        Emoji("🚦", "Traffic light"),
        Emoji("🚧", "Barrier"),
        Emoji("🔮", "Crystal ball"),
        Emoji("🏹", "Bow and arrow"),
        Emoji("👻", "Ghost"),
        Emoji("👽", "Alien"),
        Emoji("🤖", "Robot"),
        Emoji("🧦", "Socks"),
        Emoji("🧣", "Scarf"),
        Emoji("🧤", "Gloves"),
        Emoji("🧥", "Coat"),
        Emoji("👕", "Shirt"),
        Emoji("👖", "Jeans"),
        Emoji("👗", "Dress"),
        Emoji("💄", "Lipstick"),
        Emoji("🎫", "Ticket"),
        Emoji("🔋", "Battery"),
        Emoji("🔌", "Plug"),
        Emoji("💾", "Floppy disk"),
        Emoji("💿", "Disc"),
        Emoji("📺", "Television"),
        Emoji("📻", "Radio"),
        Emoji("🛒", "Cart"),
        Emoji("🎵", "Music"),
    )

    const val NONCE_SIZE_BYTES = 32
    const val COMMITMENT_SIZE_BYTES = 32

    private val DOMAIN_V1 = "cashu-nearby-sas-v1".toByteArray(Charsets.US_ASCII)
    private val COMMIT_DOMAIN_V2 = "cashu-nearby-sas-commit-v2".toByteArray(Charsets.US_ASCII)
    private val SAS_DOMAIN_V2 = "cashu-nearby-sas-v2".toByteArray(Charsets.US_ASCII)
    private val secureRandom = SecureRandom()

    fun generateNonce(random: SecureRandom = secureRandom): ByteArray =
        ByteArray(NONCE_SIZE_BYTES).also(random::nextBytes)

    /** Payer's commitment sent in `CASHU_PAYMENT_SELECT` before learning the receiver's nonce. */
    fun commitment(
        handshakeHash: ByteArray,
        requestId: String,
        payerNonce: ByteArray,
    ): ByteArray {
        require(handshakeHash.size == 32) { "Handshake hash must be 32 bytes." }
        require(payerNonce.size == NONCE_SIZE_BYTES) { "Payer nonce must be 32 bytes." }
        return MessageDigest.getInstance("SHA-256").run {
            update(COMMIT_DOMAIN_V2)
            update(handshakeHash)
            update(payerNonce)
            update(requestId.toByteArray(Charsets.UTF_8))
            digest()
        }
    }

    fun verifyCommitment(
        expectedCommitment: ByteArray,
        handshakeHash: ByteArray,
        requestId: String,
        payerNonce: ByteArray,
    ): Boolean {
        if (expectedCommitment.size != COMMITMENT_SIZE_BYTES ||
            handshakeHash.size != 32 ||
            payerNonce.size != NONCE_SIZE_BYTES
        ) {
            return false
        }
        val computed = commitment(handshakeHash, requestId, payerNonce)
        return MessageDigest.isEqual(expectedCommitment, computed)
    }

    /** The four list indexes for a commit-reveal SAS transcript, in display order. */
    fun indexesFor(
        handshakeHash: ByteArray,
        requestId: String,
        payerNonce: ByteArray,
        receiverNonce: ByteArray,
    ): List<Int> {
        require(handshakeHash.size == 32) { "Handshake hash must be 32 bytes." }
        require(payerNonce.size == NONCE_SIZE_BYTES) { "Payer nonce must be 32 bytes." }
        require(receiverNonce.size == NONCE_SIZE_BYTES) { "Receiver nonce must be 32 bytes." }
        val digest = MessageDigest.getInstance("SHA-256").run {
            update(SAS_DOMAIN_V2)
            update(handshakeHash)
            update(payerNonce)
            update(receiverNonce)
            update(requestId.toByteArray(Charsets.UTF_8))
            digest()
        }
        return List(4) { digest[it].toInt() and 0xFF }
    }

    fun emojisFor(
        handshakeHash: ByteArray,
        requestId: String,
        payerNonce: ByteArray,
        receiverNonce: ByteArray,
    ): List<Emoji> = indexesFor(handshakeHash, requestId, payerNonce, receiverNonce).map(EMOJIS::get)

    /** Legacy v1 derivation retained for vector tests only. */
    fun indexesFor(handshakeHash: ByteArray): List<Int> {
        val digest = MessageDigest.getInstance("SHA-256").run {
            update(DOMAIN_V1)
            update(handshakeHash)
            digest()
        }
        return List(4) { digest[it].toInt() and 0xFF }
    }

    fun emojisFor(handshakeHash: ByteArray): List<Emoji> = indexesFor(handshakeHash).map(EMOJIS::get)
}

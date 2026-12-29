import CryptoKit
import Foundation
import Security

/// The four emojis two phones show the first time they pay each other
/// (docs/product/nearby-pairing.md). Both phones derive them from the Noise
/// handshake hash together with fresh per-session nonces exchanged via
/// commitment and reveal over the Noise channel.
///
/// Derivation (must match on every platform):
///
/// 1. Payer generates 32-byte `payerNonce` and commits in `SELECT`:
///    `sasCommit = SHA-256(ASCII("cashu-nearby-sas-commit-v2") || handshakeHash || payerNonce || UTF-8(requestId))`
/// 2. Receiver locks `sasCommit` for the handshake, generates 32-byte `receiverNonce`,
///    and sends it in `OFFER`.
/// 3. Payer reveals `payerNonce` in `VERIFY(STARTED)`; receiver verifies `sasCommit`.
/// 4. Both sides compute:
///    `digest = SHA-256(ASCII("cashu-nearby-sas-v2") || handshakeHash || payerNonce || receiverNonce || UTF-8(requestId))`
///    and take `emojis[digest[0]], emojis[digest[1]], emojis[digest[2]], emojis[digest[3]]`
///    (each byte read unsigned 0-255, clockwise from the top).
///
/// The list is part of the contract: 256 entries, order fixed, each a single
/// code point from Emoji 5.0 or older with emoji presentation by default, so
/// Android 8 and every iOS draw it without variation selectors. Labels are
/// spoken by screen readers and printed under each emoji. Change nothing
/// without changing every platform at once.
enum NearbyEmojiCode {
    struct Emoji: Equatable, Sendable {
        let glyph: String
        let label: String
    }

    /// 256 entries. Index = one digest byte, read unsigned.
    static let emojis: [Emoji] = [
        Emoji(glyph: "🐶", label: "Dog"),
        Emoji(glyph: "🐱", label: "Cat"),
        Emoji(glyph: "🐭", label: "Mouse"),
        Emoji(glyph: "🐹", label: "Hamster"),
        Emoji(glyph: "🐰", label: "Rabbit"),
        Emoji(glyph: "🦊", label: "Fox"),
        Emoji(glyph: "🐻", label: "Bear"),
        Emoji(glyph: "🐼", label: "Panda"),
        Emoji(glyph: "🐨", label: "Koala"),
        Emoji(glyph: "🐯", label: "Tiger"),
        Emoji(glyph: "🦁", label: "Lion"),
        Emoji(glyph: "🐮", label: "Cow"),
        Emoji(glyph: "🐷", label: "Pig"),
        Emoji(glyph: "🐸", label: "Frog"),
        Emoji(glyph: "🐵", label: "Monkey"),
        Emoji(glyph: "🐔", label: "Chicken"),
        Emoji(glyph: "🐧", label: "Penguin"),
        Emoji(glyph: "🐦", label: "Bird"),
        Emoji(glyph: "🦆", label: "Duck"),
        Emoji(glyph: "🦅", label: "Eagle"),
        Emoji(glyph: "🦉", label: "Owl"),
        Emoji(glyph: "🦇", label: "Bat"),
        Emoji(glyph: "🐺", label: "Wolf"),
        Emoji(glyph: "🐗", label: "Boar"),
        Emoji(glyph: "🐴", label: "Horse"),
        Emoji(glyph: "🦄", label: "Unicorn"),
        Emoji(glyph: "🐝", label: "Bee"),
        Emoji(glyph: "🐛", label: "Caterpillar"),
        Emoji(glyph: "🦋", label: "Butterfly"),
        Emoji(glyph: "🐌", label: "Snail"),
        Emoji(glyph: "🐞", label: "Ladybug"),
        Emoji(glyph: "🐜", label: "Ant"),
        Emoji(glyph: "🦂", label: "Scorpion"),
        Emoji(glyph: "🐢", label: "Turtle"),
        Emoji(glyph: "🐍", label: "Snake"),
        Emoji(glyph: "🦎", label: "Lizard"),
        Emoji(glyph: "🦖", label: "Dinosaur"),
        Emoji(glyph: "🐙", label: "Octopus"),
        Emoji(glyph: "🦑", label: "Squid"),
        Emoji(glyph: "🦐", label: "Shrimp"),
        Emoji(glyph: "🦀", label: "Crab"),
        Emoji(glyph: "🐠", label: "Fish"),
        Emoji(glyph: "🐬", label: "Dolphin"),
        Emoji(glyph: "🐳", label: "Whale"),
        Emoji(glyph: "🦈", label: "Shark"),
        Emoji(glyph: "🐊", label: "Crocodile"),
        Emoji(glyph: "🐆", label: "Leopard"),
        Emoji(glyph: "🦓", label: "Zebra"),
        Emoji(glyph: "🦍", label: "Gorilla"),
        Emoji(glyph: "🐘", label: "Elephant"),
        Emoji(glyph: "🦏", label: "Rhino"),
        Emoji(glyph: "🐪", label: "Camel"),
        Emoji(glyph: "🦒", label: "Giraffe"),
        Emoji(glyph: "🐑", label: "Sheep"),
        Emoji(glyph: "🐐", label: "Goat"),
        Emoji(glyph: "🦌", label: "Deer"),
        Emoji(glyph: "🦔", label: "Hedgehog"),
        Emoji(glyph: "🐉", label: "Dragon"),
        Emoji(glyph: "🦃", label: "Turkey"),
        Emoji(glyph: "🍎", label: "Apple"),
        Emoji(glyph: "🍐", label: "Pear"),
        Emoji(glyph: "🍊", label: "Orange"),
        Emoji(glyph: "🍋", label: "Lemon"),
        Emoji(glyph: "🍌", label: "Banana"),
        Emoji(glyph: "🍉", label: "Watermelon"),
        Emoji(glyph: "🍇", label: "Grapes"),
        Emoji(glyph: "🍓", label: "Strawberry"),
        Emoji(glyph: "🍒", label: "Cherries"),
        Emoji(glyph: "🍍", label: "Pineapple"),
        Emoji(glyph: "🥝", label: "Kiwi"),
        Emoji(glyph: "🥥", label: "Coconut"),
        Emoji(glyph: "🥑", label: "Avocado"),
        Emoji(glyph: "🍆", label: "Eggplant"),
        Emoji(glyph: "🥔", label: "Potato"),
        Emoji(glyph: "🥕", label: "Carrot"),
        Emoji(glyph: "🌽", label: "Corn"),
        Emoji(glyph: "🥒", label: "Cucumber"),
        Emoji(glyph: "🥦", label: "Broccoli"),
        Emoji(glyph: "🍄", label: "Mushroom"),
        Emoji(glyph: "🥜", label: "Peanuts"),
        Emoji(glyph: "🍞", label: "Bread"),
        Emoji(glyph: "🥐", label: "Croissant"),
        Emoji(glyph: "🥖", label: "Baguette"),
        Emoji(glyph: "🥨", label: "Pretzel"),
        Emoji(glyph: "🥞", label: "Pancakes"),
        Emoji(glyph: "🧀", label: "Cheese"),
        Emoji(glyph: "🍗", label: "Drumstick"),
        Emoji(glyph: "🥓", label: "Bacon"),
        Emoji(glyph: "🍔", label: "Burger"),
        Emoji(glyph: "🍟", label: "Fries"),
        Emoji(glyph: "🍕", label: "Pizza"),
        Emoji(glyph: "🌭", label: "Hotdog"),
        Emoji(glyph: "🥪", label: "Sandwich"),
        Emoji(glyph: "🌮", label: "Taco"),
        Emoji(glyph: "🌯", label: "Burrito"),
        Emoji(glyph: "🥚", label: "Egg"),
        Emoji(glyph: "🥗", label: "Salad"),
        Emoji(glyph: "🍿", label: "Popcorn"),
        Emoji(glyph: "🍝", label: "Spaghetti"),
        Emoji(glyph: "🍜", label: "Noodles"),
        Emoji(glyph: "🍣", label: "Sushi"),
        Emoji(glyph: "🍦", label: "Ice cream"),
        Emoji(glyph: "🍩", label: "Donut"),
        Emoji(glyph: "🍪", label: "Cookie"),
        Emoji(glyph: "🎂", label: "Cake"),
        Emoji(glyph: "🥧", label: "Pie"),
        Emoji(glyph: "🍫", label: "Chocolate"),
        Emoji(glyph: "🍬", label: "Candy"),
        Emoji(glyph: "🍭", label: "Lollipop"),
        Emoji(glyph: "🍯", label: "Honey"),
        Emoji(glyph: "☕", label: "Coffee"),
        Emoji(glyph: "🥛", label: "Milk"),
        Emoji(glyph: "🍺", label: "Beer"),
        Emoji(glyph: "🍷", label: "Wine"),
        Emoji(glyph: "🥟", label: "Dumpling"),
        Emoji(glyph: "🌞", label: "Sun"),
        Emoji(glyph: "🌙", label: "Moon"),
        Emoji(glyph: "⭐", label: "Star"),
        Emoji(glyph: "⚡", label: "Lightning"),
        Emoji(glyph: "🔥", label: "Fire"),
        Emoji(glyph: "💧", label: "Drop"),
        Emoji(glyph: "🌊", label: "Wave"),
        Emoji(glyph: "🌈", label: "Rainbow"),
        Emoji(glyph: "☔", label: "Umbrella"),
        Emoji(glyph: "⛄", label: "Snowman"),
        Emoji(glyph: "🌵", label: "Cactus"),
        Emoji(glyph: "🌳", label: "Tree"),
        Emoji(glyph: "🌴", label: "Palm"),
        Emoji(glyph: "🍀", label: "Clover"),
        Emoji(glyph: "🍁", label: "Leaf"),
        Emoji(glyph: "🌻", label: "Sunflower"),
        Emoji(glyph: "🌹", label: "Rose"),
        Emoji(glyph: "🌷", label: "Tulip"),
        Emoji(glyph: "🌸", label: "Blossom"),
        Emoji(glyph: "🌍", label: "Globe"),
        Emoji(glyph: "🌋", label: "Volcano"),
        Emoji(glyph: "🗻", label: "Mountain"),
        Emoji(glyph: "⛅", label: "Cloud"),
        Emoji(glyph: "🌀", label: "Spiral"),
        Emoji(glyph: "🎄", label: "Christmas tree"),
        Emoji(glyph: "⚽", label: "Soccer"),
        Emoji(glyph: "🏀", label: "Basketball"),
        Emoji(glyph: "🏈", label: "Football"),
        Emoji(glyph: "⚾", label: "Baseball"),
        Emoji(glyph: "🎾", label: "Tennis"),
        Emoji(glyph: "🏐", label: "Volleyball"),
        Emoji(glyph: "🎱", label: "Billiards"),
        Emoji(glyph: "🏓", label: "Ping pong"),
        Emoji(glyph: "🥊", label: "Boxing"),
        Emoji(glyph: "⛳", label: "Golf"),
        Emoji(glyph: "🎣", label: "Fishing"),
        Emoji(glyph: "🎿", label: "Ski"),
        Emoji(glyph: "🛷", label: "Sled"),
        Emoji(glyph: "🏆", label: "Trophy"),
        Emoji(glyph: "🥇", label: "Medal"),
        Emoji(glyph: "🎲", label: "Dice"),
        Emoji(glyph: "🎮", label: "Controller"),
        Emoji(glyph: "🎳", label: "Bowling"),
        Emoji(glyph: "🎸", label: "Guitar"),
        Emoji(glyph: "🎹", label: "Piano"),
        Emoji(glyph: "🎺", label: "Trumpet"),
        Emoji(glyph: "🎻", label: "Violin"),
        Emoji(glyph: "🥁", label: "Drum"),
        Emoji(glyph: "🎷", label: "Saxophone"),
        Emoji(glyph: "🎤", label: "Microphone"),
        Emoji(glyph: "🎧", label: "Headphones"),
        Emoji(glyph: "🎨", label: "Paint"),
        Emoji(glyph: "🎬", label: "Movie"),
        Emoji(glyph: "🎪", label: "Circus"),
        Emoji(glyph: "🎈", label: "Balloon"),
        Emoji(glyph: "🎉", label: "Party"),
        Emoji(glyph: "🎁", label: "Gift"),
        Emoji(glyph: "🎃", label: "Pumpkin"),
        Emoji(glyph: "👑", label: "Crown"),
        Emoji(glyph: "🎩", label: "Top hat"),
        Emoji(glyph: "👓", label: "Glasses"),
        Emoji(glyph: "👟", label: "Sneaker"),
        Emoji(glyph: "👢", label: "Boot"),
        Emoji(glyph: "👜", label: "Handbag"),
        Emoji(glyph: "🎒", label: "Backpack"),
        Emoji(glyph: "💍", label: "Ring"),
        Emoji(glyph: "💎", label: "Gem"),
        Emoji(glyph: "🔑", label: "Key"),
        Emoji(glyph: "🔒", label: "Lock"),
        Emoji(glyph: "🔔", label: "Bell"),
        Emoji(glyph: "🔦", label: "Flashlight"),
        Emoji(glyph: "💡", label: "Light bulb"),
        Emoji(glyph: "📷", label: "Camera"),
        Emoji(glyph: "💻", label: "Laptop"),
        Emoji(glyph: "⌚", label: "Watch"),
        Emoji(glyph: "⏰", label: "Alarm clock"),
        Emoji(glyph: "⌛", label: "Hourglass"),
        Emoji(glyph: "📚", label: "Books"),
        Emoji(glyph: "📌", label: "Pin"),
        Emoji(glyph: "📎", label: "Paperclip"),
        Emoji(glyph: "📦", label: "Box"),
        Emoji(glyph: "📮", label: "Mailbox"),
        Emoji(glyph: "🔨", label: "Hammer"),
        Emoji(glyph: "🔧", label: "Wrench"),
        Emoji(glyph: "🔬", label: "Microscope"),
        Emoji(glyph: "🔭", label: "Telescope"),
        Emoji(glyph: "📡", label: "Satellite dish"),
        Emoji(glyph: "🚪", label: "Door"),
        Emoji(glyph: "🛁", label: "Bathtub"),
        Emoji(glyph: "🚿", label: "Shower"),
        Emoji(glyph: "🏮", label: "Lantern"),
        Emoji(glyph: "⚓", label: "Anchor"),
        Emoji(glyph: "🗿", label: "Statue"),
        Emoji(glyph: "🏰", label: "Castle"),
        Emoji(glyph: "🏠", label: "House"),
        Emoji(glyph: "⛺", label: "Tent"),
        Emoji(glyph: "🎡", label: "Ferris wheel"),
        Emoji(glyph: "🎢", label: "Roller coaster"),
        Emoji(glyph: "🎠", label: "Carousel"),
        Emoji(glyph: "⛲", label: "Fountain"),
        Emoji(glyph: "🗼", label: "Tower"),
        Emoji(glyph: "🌉", label: "Bridge"),
        Emoji(glyph: "🚗", label: "Car"),
        Emoji(glyph: "🚕", label: "Taxi"),
        Emoji(glyph: "🚌", label: "Bus"),
        Emoji(glyph: "🚑", label: "Ambulance"),
        Emoji(glyph: "🚒", label: "Fire engine"),
        Emoji(glyph: "🚜", label: "Tractor"),
        Emoji(glyph: "🚲", label: "Bicycle"),
        Emoji(glyph: "🛴", label: "Scooter"),
        Emoji(glyph: "🚂", label: "Train"),
        Emoji(glyph: "🚁", label: "Helicopter"),
        Emoji(glyph: "🚀", label: "Rocket"),
        Emoji(glyph: "🛸", label: "UFO"),
        Emoji(glyph: "⛵", label: "Sailboat"),
        Emoji(glyph: "🛶", label: "Canoe"),
        Emoji(glyph: "🚢", label: "Ship"),
        Emoji(glyph: "🚦", label: "Traffic light"),
        Emoji(glyph: "🚧", label: "Barrier"),
        Emoji(glyph: "🔮", label: "Crystal ball"),
        Emoji(glyph: "🏹", label: "Bow and arrow"),
        Emoji(glyph: "👻", label: "Ghost"),
        Emoji(glyph: "👽", label: "Alien"),
        Emoji(glyph: "🤖", label: "Robot"),
        Emoji(glyph: "🧦", label: "Socks"),
        Emoji(glyph: "🧣", label: "Scarf"),
        Emoji(glyph: "🧤", label: "Gloves"),
        Emoji(glyph: "🧥", label: "Coat"),
        Emoji(glyph: "👕", label: "Shirt"),
        Emoji(glyph: "👖", label: "Jeans"),
        Emoji(glyph: "👗", label: "Dress"),
        Emoji(glyph: "💄", label: "Lipstick"),
        Emoji(glyph: "🎫", label: "Ticket"),
        Emoji(glyph: "🔋", label: "Battery"),
        Emoji(glyph: "🔌", label: "Plug"),
        Emoji(glyph: "💾", label: "Floppy disk"),
        Emoji(glyph: "💿", label: "Disc"),
        Emoji(glyph: "📺", label: "Television"),
        Emoji(glyph: "📻", label: "Radio"),
        Emoji(glyph: "🛒", label: "Cart"),
        Emoji(glyph: "🎵", label: "Music"),
    ]

    static let nonceSizeBytes = 32
    static let commitmentSizeBytes = 32

    private static let domainV1 = Data("cashu-nearby-sas-v1".utf8)
    private static let commitDomainV2 = Data("cashu-nearby-sas-commit-v2".utf8)
    private static let sasDomainV2 = Data("cashu-nearby-sas-v2".utf8)

    static func generateNonce() -> Data {
        var bytes = [UInt8](repeating: 0, count: nonceSizeBytes)
        let status = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        if status != errSecSuccess {
            for i in 0..<bytes.count {
                bytes[i] = UInt8.random(in: 0...255)
            }
        }
        return Data(bytes)
    }

    /// Payer's commitment sent in `CASHU_PAYMENT_SELECT` before learning the receiver's nonce.
    static func commitment(handshakeHash: Data, requestId: String, payerNonce: Data) -> Data {
        precondition(handshakeHash.count == 32, "Handshake hash must be 32 bytes.")
        precondition(payerNonce.count == nonceSizeBytes, "Payer nonce must be 32 bytes.")
        var hasher = SHA256()
        hasher.update(data: commitDomainV2)
        hasher.update(data: handshakeHash)
        hasher.update(data: payerNonce)
        hasher.update(data: Data(requestId.utf8))
        return Data(hasher.finalize())
    }

    static func verifyCommitment(
        _ expectedCommitment: Data,
        handshakeHash: Data,
        requestId: String,
        payerNonce: Data
    ) -> Bool {
        guard expectedCommitment.count == commitmentSizeBytes,
              handshakeHash.count == 32,
              payerNonce.count == nonceSizeBytes
        else { return false }
        let computed = commitment(
            handshakeHash: handshakeHash,
            requestId: requestId,
            payerNonce: payerNonce
        )
        var diff: UInt8 = 0
        for (a, b) in zip(expectedCommitment, computed) {
            diff |= (a ^ b)
        }
        return diff == 0
    }

    /// The four list indexes for a commit-reveal SAS transcript, in display order.
    static func indexes(
        for handshakeHash: Data,
        requestId: String,
        payerNonce: Data,
        receiverNonce: Data
    ) -> [Int] {
        precondition(handshakeHash.count == 32, "Handshake hash must be 32 bytes.")
        precondition(payerNonce.count == nonceSizeBytes, "Payer nonce must be 32 bytes.")
        precondition(receiverNonce.count == nonceSizeBytes, "Receiver nonce must be 32 bytes.")
        var hasher = SHA256()
        hasher.update(data: sasDomainV2)
        hasher.update(data: handshakeHash)
        hasher.update(data: payerNonce)
        hasher.update(data: receiverNonce)
        hasher.update(data: Data(requestId.utf8))
        let digest = Array(hasher.finalize())
        return (0..<4).map { Int(digest[$0]) }
    }

    static func emojis(
        for handshakeHash: Data,
        requestId: String,
        payerNonce: Data,
        receiverNonce: Data
    ) -> [Emoji] {
        indexes(
            for: handshakeHash,
            requestId: requestId,
            payerNonce: payerNonce,
            receiverNonce: receiverNonce
        ).map { emojis[$0] }
    }

    /// Legacy v1 derivation retained for vector tests only.
    static func indexes(for handshakeHash: Data) -> [Int] {
        var hasher = SHA256()
        hasher.update(data: domainV1)
        hasher.update(data: handshakeHash)
        let digest = Array(hasher.finalize())
        return (0..<4).map { Int(digest[$0]) }
    }

    static func emojis(for handshakeHash: Data) -> [Emoji] {
        indexes(for: handshakeHash).map { emojis[$0] }
    }
}

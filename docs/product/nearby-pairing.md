# Nearby pairing: the emoji check

The first time someone pays a phone they have not paid before, both phones
show the same four emojis. The payer confirms they match, the phone is
remembered, and every later payment to it skips the check. This replaces the
6-digit safety code everywhere.

Android and iOS implement this identically. Anything below marked
**contract** must match byte for byte on both platforms.

## Flows

**First payment to a new phone (payer)**

1. Discover → tap the phone. The Noise XX session and SELECT/OFFER exchange run
   as before.
2. When the OFFER arrives and the receiver is not remembered, the payer enters
   **Verifying**: both phones show the four emojis.
3. **They match** → the receiver is remembered at once (saved label = its
   advertised name) and the payer moves to the amount, review and pay steps,
   unchanged except that review no longer shows a safety code or a Remember
   checkbox.
4. **They don't match** → the session is closed and nothing is sent or saved.

**Remembered phone.** Discover → amount → review → pay. No emoji step, and the
receiver never shows one.

**Possible impersonation** (a new key using a saved receiver's name). Verifying
is mandatory and shows the existing caution line above the emojis. Confirming
remembers the new key and forgets every other saved entry that shares its
saved label or last-seen name, so the warning does not repeat.

**Receiver.** Shows the same emojis over its Cashu Request while the payer
checks. It can stop the check ("They don't match") but does not confirm; only
the payer, who is the one sending money, decides. When the payer confirms, the
receiver shows **Matched** briefly and then the usual receive flow. The
receiver remembers nothing.

## Emoji code (contract)

The emoji code uses a three-move commit-reveal piggybacked onto the existing
`SELECT` → `OFFER` → `VERIFY(STARTED)` messages over the established Noise XX
channel, binding both peers' fresh 32-byte nonces to the Noise handshake hash
and the active request ID with no extra roundtrips:

1. In `CASHU_PAYMENT_SELECT`, the payer generates a fresh 32-byte `payerNonce`,
   computes
   `sasCommit = SHA-256(ASCII("cashu-nearby-sas-commit-v2") || handshakeHash || payerNonce || UTF-8(requestId))`,
   and includes `sasCommit` in TLV `0x02` (32 bytes).
2. The receiver locks `sasCommit` once for that `(handshakeHash, requestId)`,
   generates a fresh 32-byte `receiverNonce`, and returns `receiverNonce` in
   `CASHU_PAYMENT_OFFER` (TLV `0x03`, 32 bytes).
3. When the receiver is not remembered, the payer enters **Verifying** and
   reveals `payerNonce` in `CASHU_PAYMENT_VERIFY` (`STARTED`, TLV `0x03`,
   32 bytes). The receiver verifies `sasCommit` in constant time before
   entering **Verifying**.
4. Both sides compute:
   `digest = SHA-256(ASCII("cashu-nearby-sas-v2") || handshakeHash || payerNonce || receiverNonce || UTF-8(requestId))`
   and take `EMOJIS[digest[0]]`, `EMOJIS[digest[1]]`, `EMOJIS[digest[2]]`,
   `EMOJIS[digest[3]]` (bytes unsigned), shown clockwise from the top.
- 4 × 8 bits = 32 bits, freshly committed per session.
- The list lives in `NearbyEmojiCode` (Android `bitchat-pay/.../crypto/NearbyEmojiCode.kt`,
  iOS `ios/CashuWallet/BitchatPay/Crypto/NearbyEmojiCode.swift`), generated from one source.
  Every entry is one code point from Emoji 5.0 or older (Android 8 draws it)
  with emoji presentation by default, and has a unique short label.

Test vector (v2 commit-reveal):

- `handshakeHash`: `00 01 02 … 1f`
- `requestId`: `"req-1"`
- `payerNonce`: `11` × 32
- `receiverNonce`: `22` × 32
- `sasCommit`: `72f238a55abec8dc7ad850e0b44e4bca3cd01466866c5d2bfebf7495242b405c`
- `digest[0..4]`: `a0 c4 0f 87` → 🎺 Trumpet, 📮 Mailbox, 🐔 Chicken, 🌋 Volcano

## Wire (contract)

- `CASHU_PAYMENT_SELECT (0x33)` adds optional TLV `0x02` (1-byte length =
  `0x20`, 32-byte `sasCommit`).
- `CASHU_PAYMENT_OFFER (0x30)` adds optional TLV `0x03` (1-byte length =
  `0x20`, 32-byte `receiverNonce`). Unremembered payers require TLV `0x03`
  before starting verification.

Noise payload `CASHU_PAYMENT_VERIFY (0x34)`, TLV body:

| TLV | Length | Value |
|---|---|---|
| `0x01` request ID | 1-byte length | UTF-8 request ID |
| `0x02` status | 1 | `0x01` STARTED, `0x02` MATCHED, `0x03` STOPPED |
| `0x03` nonce (optional) | 32 | 32-byte `payerNonce` reveal on `STARTED` (forbidden on `MATCHED`/`STOPPED`) |

Unknown TLVs or statuses make the payload invalid (ignored). No text travels.

- Payer → receiver: `STARTED` (with `payerNonce` revealing the committed nonce
  from `SELECT`) when it enters Verifying, re-sent every 2 s while Verifying
  (idempotent with the same `payerNonce`). `MATCHED` on confirm, `STOPPED` on
  "They don't match", each sent redundantly like receipts.
- Receiver → payer: `STOPPED` on "They don't match", sent redundantly.
- The receiver acts on VERIFY only for its active, armed request, from a peer
  with a fresh `SELECT` on that exact Noise handshake whose `payerNonce`
  matches the locked `sasCommit`. A TOKEN arriving while it is Verifying counts
  as MATCHED.
- The receiver keeps the session of a payer that sent `SELECT` for its active
  request for 120 s after that payer's last `SELECT`, so a payer can take its
  time over the amount. Other quiet sessions are dropped after 15 s. When all
  slots are taken, an older quiet session can still be dropped to make room.
- Choosing a receiver always runs a new handshake, also for a remembered phone
  that is still connected: a session accepts one `sasCommit` only.
- Before sending a TOKEN, a payer that has heard nothing from the receiver for
  10 s repeats its `SELECT` (same `sasCommit`) and waits for the `OFFER`. If
  none comes it runs a new handshake with the same receiver key. No TOKEN is
  sent until the receiver answers; if it never does, the payment fails and the
  ecash stays with the payer.
- After STOPPED either side resets that Noise session; the receiver goes back
  to Broadcasting with the request still open.

### When one side leaves

- A payer that leaves before paying (Back, closing the sheet, choosing someone
  else) sends `STOPPED` from any step after the handshake, not only from
  Verifying. The receiver acts on it while Verifying or Connected to that payer.
- A receiver that closes or replaces its request sends
  `CASHU_PAYMENT_CANCEL (0x31)`. A payer connected for that request, or whose
  receiver sends `LEAVE`, ends in Failure with the reason `REQUEST_INACTIVE` and
  sends nothing. Once a TOKEN is out neither changes anything: only the receipt,
  or the mint, says what became of the ecash.
- Those goodbyes are the last frames before Bluetooth stops. The transport stops
  scanning and advertising at once, but closes its links only when the frames
  queued on them have gone out (at most about a second).
- A goodbye can still be lost: the app was killed, or the phone walked off. The
  payer announces itself every 4 s while its sheet is open; a receiver that has
  heard nothing from a connected payer for 15 s stops showing it as connected. It
  keeps that payer's `SELECT`, so a payment that still arrives is taken.

## Claimed is paid

Once the receiver has claimed the ecash at the mint that issued it, the payment
has happened: the payer can't take it back. Moving it to the receiver's own mint
comes after that. If the move fails, the receiver still answers ACCEPTED, keeps
the money at the mint it came from, and its receipt names that mint. If the
source mint has paid but the receiver's mint has not credited it yet, the receipt
names the receiver's mint and the amount on its way. REJECTED is only for ecash
that was not claimed. NFC follows the same rule.

## States

Payer: `… Handshaking → Verifying → ReadyToConfirm → Sending → …`.
Verifying carries the four indexes. A stop ends in Failure, marked as stopped
locally or by the receiver.

Receiver: `Broadcasting → Verifying → Connected (matched) → Receiving → …`.
Verifying carries the four indexes and the sender's name when known.

## Screens

**Discover (payer).** Who you are, the radar, then what it found. The sheet's
top button is X (close) here, a back arrow only while a phone is connecting
and on the later steps.
- Top: "You appear as" over your name in a large title style, with Edit, which
  opens the name sheet.
- Radar: you at the centre as a dot (never a monogram, so the centre never
  repeats a phone's initial), two hairline rings, and other phones as
  monogram circles with their names underneath. A slow sweep turns once every
  6 s, and each phone pings as the sweep passes: it swells 6% and a thin ring
  spreads out from it. Phones arrive and leave with a fade from 92% size; past
  four phones the names fade and the circles ease to the smaller size. While
  a phone is connecting, the sweep fades out and the other phones dim to
  match their rows. Reduce Motion hides the sweep and pings.
- The radar holds its place: its band depends only on the page's height, the
  name and the text size, never on what was found, so it doesn't jump when a
  second phone turns the card into a list. It is at most 300 pt (320dp on
  Android) and gives up size on a short screen or at large text, never under
  200; past that the page scrolls.
- Under the radar the empty line, the one phone's card and the list replace
  each other with a fade through, so two are never read at once. In the list a
  phone that turns up fades in and the others make room.
- One phone found: a card docked at the bottom, 12 from the edges, corners 36.
  Monogram, name, and "New", "Remembered" or the caution line; the amount
  large ("Any amount" in grey when the request sets none) with the memo right
  under it; then **Pay {name}**, with a spinner while connecting (tapping it
  again cancels). The button is the sheet's main action, solid ink on both
  apps, since a grey fill vanishes on the grey card. It only connects: the payment is confirmed
  on a later screen, whose button stays the quiet one.
- Several phones: plain rows on the page, no box and no hairlines, ordered as
  before. An open request says "Any amount" in grey in the amount's place.
  *(2026-12-25: the "You appear as" header, the card and the bare rows are
  back, after a version that set the facts as detail rows in a grouped box
  with Pay pinned under them. A name and an amount set large say who and how
  much at a glance, and small label and value rows did not. The card now
  docks at the bottom instead of floating mid-screen.)*

**Bluetooth setup (payer).** The sheet's first face while Nearby can't look
yet: one large glyph, a title, one line and one button, as before; only the
words changed. Not asked yet: radio waves, "Pay people nearby", the button
"Allow Bluetooth". Refused (iOS): the waves struck through, "Bluetooth is off
for Cashu" and "Open Settings", since the system won't ask again. Bluetooth
off: "Bluetooth is off", "Open Settings" and "Check Again". Android keeps its
Bluetooth glyphs and, as the system may still ask once more, "Allow
Bluetooth" with an "Open Settings" link under it after a refusal. When
Bluetooth (or Location) comes back on, both the payer's sheet and the Cashu
Request go on by themselves; "Check Again" is only there in case the system
doesn't tell.

**Check the emojis (both phones).**
- Four emojis at 96 pt/dp, each with its label under it, on a circle.
- They orbit very slowly, one turn every **240 s**, and stay upright.
- The angle comes from the wall clock (`epochMillis mod 240000`), so two
  phones side by side show the same positions.
- Entrance: each emoji springs in, 80 ms after the previous one, with a light
  haptic. On match the emojis gather to the centre into a check mark, with the
  success haptic.
- Reduce Motion: a still 2×2 grid in code order.
- Screen readers hear the four labels in order.

**Review (payer).** Send's review: who you pay, the amount large, the mint it
comes from under it, and Pay pinned at the bottom. The memo is the only detail
row, shown when the request has one. The amount and the mint are not listed
again as rows. *(2026-12-26: they were, right under the same two facts.)*

**Receiver radar (Cashu Request).** One line under the QR with the pay
radar's two rings before it, at the line's height, you as a dot at the centre:
`"Visible nearby as {name}"` with a ring leaving you every 1.3 s, switching to
`"{name} connected"` with the rings at rest and the payer as a dot on the outer
ring once a payer connects. While you are visible your name is underlined and
the line is the button that edits it; while a payer is connected it takes no
taps. In the setup states (permission, Bluetooth off, or Location off on older
Android) the field dims, the line reads `"Nearby is off."` and the fix, and the
line is the button for that. On Android the button asks again after a refusal
for as long as the system will show its question, and opens the app's settings
after that. The rings grow with the text and
never take room from the QR. A change happens in place: the old words go, the
new ones come, and the rings move with them. *(2026-12-26: a "Nearby name" row
under the line repeated the name and held the edit.)*

## Copy

| Where | Words |
|---|---|
| Discover header | "You appear as" / "{name}" / "Edit" |
| Discover, one phone | "{name}" / "New" or "Remembered" or the caution line; the amount or "Any amount"; the memo; button "Pay {name}" |
| Check title | "Check the emojis" |
| Check, payer | "{name} should show the same four." / buttons "They match", "They don't match" |
| Check, receiver | "{name} wants to pay you. They should see the same four." (no name: "Someone wants to pay you. …") / "They don't match" |
| Matched (receiver) | "Matched" |
| Stopped by payer (payer's status) | "Stopped" / "Nothing was sent." |
| Stopped by receiver (payer's status) | "Stopped" / "They said the emojis didn't match. Nothing was sent." |
| Receiver radar | "Visible nearby as {name}" / "{name} connected" / "Nearby is off. Allow Bluetooth" |

## Emoji list (contract)

Index, emoji and label, in order.

| | | | | | | | |
|---|---|---|---|---|---|---|---|
| 0 🐶 Dog | 1 🐱 Cat | 2 🐭 Mouse | 3 🐹 Hamster | 4 🐰 Rabbit | 5 🦊 Fox | 6 🐻 Bear | 7 🐼 Panda |
| 8 🐨 Koala | 9 🐯 Tiger | 10 🦁 Lion | 11 🐮 Cow | 12 🐷 Pig | 13 🐸 Frog | 14 🐵 Monkey | 15 🐔 Chicken |
| 16 🐧 Penguin | 17 🐦 Bird | 18 🦆 Duck | 19 🦅 Eagle | 20 🦉 Owl | 21 🦇 Bat | 22 🐺 Wolf | 23 🐗 Boar |
| 24 🐴 Horse | 25 🦄 Unicorn | 26 🐝 Bee | 27 🐛 Caterpillar | 28 🦋 Butterfly | 29 🐌 Snail | 30 🐞 Ladybug | 31 🐜 Ant |
| 32 🦂 Scorpion | 33 🐢 Turtle | 34 🐍 Snake | 35 🦎 Lizard | 36 🦖 Dinosaur | 37 🐙 Octopus | 38 🦑 Squid | 39 🦐 Shrimp |
| 40 🦀 Crab | 41 🐠 Fish | 42 🐬 Dolphin | 43 🐳 Whale | 44 🦈 Shark | 45 🐊 Crocodile | 46 🐆 Leopard | 47 🦓 Zebra |
| 48 🦍 Gorilla | 49 🐘 Elephant | 50 🦏 Rhino | 51 🐪 Camel | 52 🦒 Giraffe | 53 🐑 Sheep | 54 🐐 Goat | 55 🦌 Deer |
| 56 🦔 Hedgehog | 57 🐉 Dragon | 58 🦃 Turkey | 59 🍎 Apple | 60 🍐 Pear | 61 🍊 Orange | 62 🍋 Lemon | 63 🍌 Banana |
| 64 🍉 Watermelon | 65 🍇 Grapes | 66 🍓 Strawberry | 67 🍒 Cherries | 68 🍍 Pineapple | 69 🥝 Kiwi | 70 🥥 Coconut | 71 🥑 Avocado |
| 72 🍆 Eggplant | 73 🥔 Potato | 74 🥕 Carrot | 75 🌽 Corn | 76 🥒 Cucumber | 77 🥦 Broccoli | 78 🍄 Mushroom | 79 🥜 Peanuts |
| 80 🍞 Bread | 81 🥐 Croissant | 82 🥖 Baguette | 83 🥨 Pretzel | 84 🥞 Pancakes | 85 🧀 Cheese | 86 🍗 Drumstick | 87 🥓 Bacon |
| 88 🍔 Burger | 89 🍟 Fries | 90 🍕 Pizza | 91 🌭 Hotdog | 92 🥪 Sandwich | 93 🌮 Taco | 94 🌯 Burrito | 95 🥚 Egg |
| 96 🥗 Salad | 97 🍿 Popcorn | 98 🍝 Spaghetti | 99 🍜 Noodles | 100 🍣 Sushi | 101 🍦 Ice cream | 102 🍩 Donut | 103 🍪 Cookie |
| 104 🎂 Cake | 105 🥧 Pie | 106 🍫 Chocolate | 107 🍬 Candy | 108 🍭 Lollipop | 109 🍯 Honey | 110 ☕ Coffee | 111 🥛 Milk |
| 112 🍺 Beer | 113 🍷 Wine | 114 🥟 Dumpling | 115 🌞 Sun | 116 🌙 Moon | 117 ⭐ Star | 118 ⚡ Lightning | 119 🔥 Fire |
| 120 💧 Drop | 121 🌊 Wave | 122 🌈 Rainbow | 123 ☔ Umbrella | 124 ⛄ Snowman | 125 🌵 Cactus | 126 🌳 Tree | 127 🌴 Palm |
| 128 🍀 Clover | 129 🍁 Leaf | 130 🌻 Sunflower | 131 🌹 Rose | 132 🌷 Tulip | 133 🌸 Blossom | 134 🌍 Globe | 135 🌋 Volcano |
| 136 🗻 Mountain | 137 ⛅ Cloud | 138 🌀 Spiral | 139 🎄 Christmas tree | 140 ⚽ Soccer | 141 🏀 Basketball | 142 🏈 Football | 143 ⚾ Baseball |
| 144 🎾 Tennis | 145 🏐 Volleyball | 146 🎱 Billiards | 147 🏓 Ping pong | 148 🥊 Boxing | 149 ⛳ Golf | 150 🎣 Fishing | 151 🎿 Ski |
| 152 🛷 Sled | 153 🏆 Trophy | 154 🥇 Medal | 155 🎲 Dice | 156 🎮 Controller | 157 🎳 Bowling | 158 🎸 Guitar | 159 🎹 Piano |
| 160 🎺 Trumpet | 161 🎻 Violin | 162 🥁 Drum | 163 🎷 Saxophone | 164 🎤 Microphone | 165 🎧 Headphones | 166 🎨 Paint | 167 🎬 Movie |
| 168 🎪 Circus | 169 🎈 Balloon | 170 🎉 Party | 171 🎁 Gift | 172 🎃 Pumpkin | 173 👑 Crown | 174 🎩 Top hat | 175 👓 Glasses |
| 176 👟 Sneaker | 177 👢 Boot | 178 👜 Handbag | 179 🎒 Backpack | 180 💍 Ring | 181 💎 Gem | 182 🔑 Key | 183 🔒 Lock |
| 184 🔔 Bell | 185 🔦 Flashlight | 186 💡 Light bulb | 187 📷 Camera | 188 💻 Laptop | 189 ⌚ Watch | 190 ⏰ Alarm clock | 191 ⌛ Hourglass |
| 192 📚 Books | 193 📌 Pin | 194 📎 Paperclip | 195 📦 Box | 196 📮 Mailbox | 197 🔨 Hammer | 198 🔧 Wrench | 199 🔬 Microscope |
| 200 🔭 Telescope | 201 📡 Satellite dish | 202 🚪 Door | 203 🛁 Bathtub | 204 🚿 Shower | 205 🏮 Lantern | 206 ⚓ Anchor | 207 🗿 Statue |
| 208 🏰 Castle | 209 🏠 House | 210 ⛺ Tent | 211 🎡 Ferris wheel | 212 🎢 Roller coaster | 213 🎠 Carousel | 214 ⛲ Fountain | 215 🗼 Tower |
| 216 🌉 Bridge | 217 🚗 Car | 218 🚕 Taxi | 219 🚌 Bus | 220 🚑 Ambulance | 221 🚒 Fire engine | 222 🚜 Tractor | 223 🚲 Bicycle |
| 224 🛴 Scooter | 225 🚂 Train | 226 🚁 Helicopter | 227 🚀 Rocket | 228 🛸 UFO | 229 ⛵ Sailboat | 230 🛶 Canoe | 231 🚢 Ship |
| 232 🚦 Traffic light | 233 🚧 Barrier | 234 🔮 Crystal ball | 235 🏹 Bow and arrow | 236 👻 Ghost | 237 👽 Alien | 238 🤖 Robot | 239 🧦 Socks |
| 240 🧣 Scarf | 241 🧤 Gloves | 242 🧥 Coat | 243 👕 Shirt | 244 👖 Jeans | 245 👗 Dress | 246 💄 Lipstick | 247 🎫 Ticket |
| 248 🔋 Battery | 249 🔌 Plug | 250 💾 Floppy disk | 251 💿 Disc | 252 📺 Television | 253 📻 Radio | 254 🛒 Cart | 255 🎵 Music |

import XCTest
import SwiftUI
@testable import CashuWallet

/// The advance rule is the subtle part of word-by-word seed entry, so it is
/// pinned here rather than left to the view. Android twin:
/// `android/app/src/test/java/com/cashu/me/security/SeedPhraseEntryTest.kt`.
final class SeedPhraseEntryTests: XCTestCase {

    private let vector = Array(repeating: "abandon", count: 11) + ["about"]

    private func entry(typing words: [String]) -> SeedPhraseEntry {
        var entry = SeedPhraseEntry()
        for word in words { entry.typed("\(word) ") }
        return entry
    }

    @MainActor
    func testRecoveryGridFitsNarrowAndAccessibilityWidths() throws {
        let words = ["abstract", "daughter", "elephant", "festival", "hospital", "illusion",
                     "keyboard", "language", "material", "negative", "ordinary", "possible"]
        for size in [DynamicTypeSize.large, .accessibility3] {
            for scheme in [ColorScheme.light, .dark] {
                let view = RecoveryWordGrid(words: words)
                    .padding(20)
                    .frame(width: 280)
                    .environment(\.dynamicTypeSize, size)
                    .environment(\.colorScheme, scheme)
                    .background(scheme == .dark ? Color.black : Color.white)
                let renderer = ImageRenderer(content: view)
                renderer.scale = 2
                let image = try XCTUnwrap(renderer.uiImage)
                XCTAssertEqual(image.size.width, 280, accuracy: 0.5)
                XCTAssertGreaterThan(image.size.height, 160)
                let attachment = XCTAttachment(image: image)
                attachment.name = "recovery-words-\(size)-\(scheme)"
                attachment.lifetime = .keepAlways
                add(attachment)
            }
        }
    }

    // MARK: - Committing

    func testSpaceCommitsTheWordAndAdvances() {
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.typed("abandon "), .advanced)
        XCTAssertEqual(entry.words[0], "abandon")
        XCTAssertEqual(entry.index, 1)
        XCTAssertEqual(entry.draft, "")
    }

    func testTypingWithoutASpaceCommitsNothing() {
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.typed("abando"), SeedCommitOutcome.none)
        XCTAssertEqual(entry.index, 0)
        XCTAssertEqual(entry.draft, "abando")
    }

    func testTheNextKeyCommitsWhatIsInTheField() {
        var entry = SeedPhraseEntry()
        entry.typed("abandon")
        XCTAssertEqual(entry.commit(), .advanced)
        XCTAssertEqual(entry.words[0], "abandon")
    }

    func testCommittingAnEmptyFieldIsIgnored() {
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.commit(), .ignored)
    }

    /// The whole reason exact matches never auto-advance: "add" is a word *and*
    /// a prefix of "addict" and "address". Committing it must yield "add".
    func testAnExactWordCommitsAsItselfEvenWhenLongerWordsSharePrefix() {
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.typed("add "), .advanced)
        XCTAssertEqual(entry.words[0], "add")
    }

    func testAUniquePrefixCompletesOnCommit() {
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.typed("abando "), .advanced)
        XCTAssertEqual(entry.words[0], "abandon")
    }

    func testAnAmbiguousPrefixIsRejectedAndNothingMoves() {
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.typed("ad "), .rejected)
        XCTAssertEqual(entry.index, 0)
        XCTAssertEqual(entry.draft, "ad")
        // The rejected text does sit in slot 0 — the live slot *is* the draft —
        // but it is neither settled nor complete.
        XCTAssertFalse(entry.isSettled(0))
        XCTAssertFalse(entry.isComplete)
    }

    func testANonWordIsRejectedAndStaysInTheFieldToBeFixed() {
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.typed("zzzz "), .rejected)
        XCTAssertEqual(entry.draft, "zzzz")
        XCTAssertEqual(entry.index, 0)
    }

    func testCasingIsNormalisedOnTheWayIn() {
        var entry = SeedPhraseEntry()
        entry.typed("ABANDON ")
        XCTAssertEqual(entry.words[0], "abandon")
    }

    // MARK: - Multi-word input

    func testAMultiWordBurstCommitsEachWordAndKeepsTheTail() {
        var entry = SeedPhraseEntry()
        entry.typed("abandon ability abl")
        XCTAssertEqual(entry.words[0], "abandon")
        XCTAssertEqual(entry.words[1], "ability")
        XCTAssertEqual(entry.index, 2)
        XCTAssertEqual(entry.draft, "abl")
    }

    func testARejectedWordHaltsTheBurstSoNothingLandsInTheWrongSlot() {
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.typed("abandon zzzz ability"), .rejected)
        XCTAssertEqual(entry.words[0], "abandon")
        XCTAssertEqual(entry.index, 1)
        XCTAssertEqual(entry.draft, "zzzz")
        XCTAssertEqual(entry.words[2], "")
    }

    // MARK: - Completion

    func testTheTwelfthWordCompletesRatherThanAdvancing() {
        var entry = self.entry(typing: Array(vector.dropLast()))
        XCTAssertEqual(entry.index, 11)
        XCTAssertEqual(entry.typed("about "), .completed)
        XCTAssertTrue(entry.isComplete)
        XCTAssertEqual(entry.phrase, vector.joined(separator: " "))
    }

    /// The CTA arms on a valid but uncommitted last word — the user should not
    /// have to press space after the twelfth. This falls out of the live slot
    /// being part of `words`.
    func testTheLastWordCountsBeforeItIsCommitted() {
        var entry = self.entry(typing: Array(vector.dropLast()))
        entry.typed("about")
        XCTAssertTrue(entry.isComplete)
        XCTAssertEqual(entry.phrase, vector.joined(separator: " "))
    }

    func testAPartialLastWordDoesNotArmTheCta() {
        var entry = self.entry(typing: Array(vector.dropLast()))
        entry.typed("abou")
        XCTAssertFalse(entry.isComplete)
    }

    func testCommittingAnEditedWordJumpsToWhateverIsStillEmpty() {
        var entry = self.entry(typing: ["abandon", "ability", "able"])
        entry.jump(to: 1)
        entry.typed("about ")
        XCTAssertEqual(entry.words[1], "about")
        XCTAssertEqual(entry.index, 3, "The next empty slot, not slot 2")
    }

    // MARK: - Stepping back

    func testBackspaceOnAnEmptyFieldStepsBackAndRestoresTheWord() {
        var entry = self.entry(typing: ["abandon", "ability"])
        XCTAssertEqual(entry.index, 2)
        XCTAssertTrue(entry.stepBack())
        XCTAssertEqual(entry.index, 1)
        XCTAssertEqual(entry.draft, "ability")
    }

    func testBackspaceAtTheFirstWordDoesNothing() {
        var entry = SeedPhraseEntry()
        XCTAssertFalse(entry.stepBack())
    }

    // MARK: - The rail

    func testTheLiveSlotIsNeverDrawnAsSettled() {
        var entry = self.entry(typing: ["abandon"])
        entry.typed("abil")
        XCTAssertTrue(entry.isSettled(0))
        XCTAssertFalse(entry.isSettled(1), "Slot 1 is being edited right now")
        XCTAssertFalse(entry.isSettled(2))
    }

    func testJumpingBackLeavesThatSlotUnsettled() {
        var entry = self.entry(typing: ["abandon", "ability"])
        entry.jump(to: 0)
        XCTAssertFalse(entry.isSettled(0))
        XCTAssertTrue(entry.isSettled(1))
    }

    // MARK: - Pasting

    func testPastingTwelveValidWordsFillsEverySlot() {
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.fill(from: vector.joined(separator: " ")), .filled)
        XCTAssertTrue(entry.isComplete)
        XCTAssertEqual(entry.index, 11)
    }

    func testPastingToleratesMessyWhitespaceAndCasing() {
        var entry = SeedPhraseEntry()
        let messy = "  ABANDON\n abandon\tabandon abandon abandon abandon "
            + "abandon abandon abandon abandon abandon   ABOUT  "
        XCTAssertEqual(entry.fill(from: messy), .filled)
        XCTAssertEqual(entry.phrase, vector.joined(separator: " "))
    }

    func testPastingFewerThanTwelveLandsOnTheNextWordToType() {
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.fill(from: "abandon ability able about"), .partial(4))
        XCTAssertEqual(entry.index, 4)
        XCTAssertFalse(entry.isComplete)
    }

    func testPastingTwelveWithOneBadWordLandsOnThatWord() {
        var broken = vector
        broken[3] = "zzzz"
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.fill(from: broken.joined(separator: " ")), .invalid(3))
        XCTAssertEqual(entry.index, 3)
        XCTAssertEqual(entry.draft, "zzzz")
    }

    /// A 24-word phrase is dropped to 12 rather than half-filled silently — the
    /// wallet only restores 12 words, and the caller says so.
    func testPastingTwentyFourWordsKeepsTwelveAndReportsThem() {
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.fill(from: (vector + vector).joined(separator: " ")), .filled)
        XCTAssertEqual(entry.words.count, 12)
        XCTAssertEqual(entry.phrase, vector.joined(separator: " "))
    }

    func testPastingSomethingThatIsNotAPhraseIsRefused() {
        var entry = SeedPhraseEntry()
        XCTAssertEqual(entry.fill(from: "https://mint.example"), .unusable)
        XCTAssertEqual(entry.fill(from: "   "), .unusable)
    }

    func testEditingAnyWordLeavesTheReviewGrid() {
        var entry = SeedPhraseEntry()
        entry.fill(from: vector.joined(separator: " "))
        entry.markReviewing()
        XCTAssertTrue(entry.isReviewing)
        entry.jump(to: 2)
        XCTAssertFalse(entry.isReviewing)
    }

    // MARK: - Suggestions

    func testTheFieldOffersCompletionsForWhatIsTyped() {
        var entry = SeedPhraseEntry()
        entry.typed("add")
        XCTAssertEqual(entry.completions, ["add", "addict", "address"])
        XCTAssertEqual(SeedPhraseEntry().completions, [])
    }

    // MARK: - Wordlist completions

    /// `bip39Completions` binary-searches, so lexicographic order is a
    /// correctness precondition, not a nicety.
    func testSortedWordListIsLexicographicAndComplete() {
        XCTAssertEqual(bip39SortedWords.count, 2048)
        XCTAssertEqual(bip39SortedWords, bip39SortedWords.sorted())
        XCTAssertEqual(Set(bip39SortedWords), bip39WordList)
    }

    func testCompletionsRespectTheLimitAndNeedTwoCharacters() {
        XCTAssertEqual(bip39Completions(prefix: "add"), ["add", "addict", "address"])
        XCTAssertEqual(bip39Completions(prefix: "add", limit: 2), ["add", "addict"])
        XCTAssertEqual(bip39Completions(prefix: "a"), [])
        XCTAssertEqual(bip39Completions(prefix: "zzz"), [])
    }

    /// The binary search must not walk off either end of the list.
    func testCompletionsHandleTheListEdges() {
        XCTAssertEqual(bip39Completions(prefix: "abandon"), ["abandon"])
        XCTAssertEqual(bip39Completions(prefix: "zoo"), ["zoo"])
    }

    // MARK: - Shared restore host state

    @MainActor
    func testRestoreHostsKeepIndependentSeedAndMintState() async {
        let wallet = FakeRestoreWallet()
        wallet.previews["https://mint.example"] = MintPreviewInfo(name: "Mint", iconUrl: nil, methods: [])
        let settings = RestoreFlowModel(wording: .settings)
        let onboarding = RestoreFlowModel(wording: .onboarding)
        settings.pasteSeed(vector.joined(separator: " "), using: wallet)
        settings.pasteMints("https://mint.example", using: wallet)
        await settings.fetchStagedMintInfo("https://mint.example", using: wallet)?.value
        XCTAssertTrue(settings.seedEntry.isComplete)
        XCTAssertEqual(settings.stagedMintNames, ["https://mint.example": "Mint"])
        XCTAssertFalse(onboarding.seedEntry.isComplete)
        XCTAssertTrue(onboarding.mintsToRestore.isEmpty)
        XCTAssertTrue(onboarding.stagedMintNames.isEmpty)
        XCTAssertNil(onboarding.seedNotice)
    }

    @MainActor
    func testRestorePasteValidatesCompletePhraseAndClearsStaleNotice() {
        let wallet = FakeRestoreWallet()
        let state = RestoreFlowModel(wording: .settings)
        state.pasteSeed(nil, using: wallet)
        XCTAssertNotNil(state.seedNotice)
        let phrase = vector.joined(separator: " ")
        var checkedPhrase: String?
        wallet.validate = { checkedPhrase = $0; return true }
        state.pasteSeed(phrase, using: wallet)
        XCTAssertEqual(checkedPhrase, phrase)
        XCTAssertTrue(state.isSeedFieldFocused)
        XCTAssertTrue(state.seedEntry.isComplete)
        XCTAssertFalse(state.seedEntry.isReviewing)
        XCTAssertNil(state.seedNotice)
    }

    @MainActor
    func testRestoreChecksumFailureEntersReviewAndDismissesKeyboard() {
        let wallet = FakeRestoreWallet()
        wallet.validate = { _ in false }
        let state = RestoreFlowModel(wording: .settings)
        state.isSeedFieldFocused = true
        state.pasteSeed(vector.joined(separator: " "), using: wallet)
        XCTAssertFalse(state.isSeedFieldFocused)
        XCTAssertTrue(state.seedEntry.isReviewing)
        XCTAssertEqual(state.seedNotice?.message, SeedEntryCopy.checksumBody)
        XCTAssertEqual(state.seedNotice?.title, SeedEntryCopy.checksumTitle)
    }

    @MainActor
    func testRestorePartialAndInvalidPastesNeverRunChecksum() {
        let wallet = FakeRestoreWallet()
        wallet.validate = { _ in
            XCTFail("Checksum must wait until every word is valid")
            return false
        }
        let state = RestoreFlowModel(wording: .settings)
        func pasteKeepsFocus(_ content: String) -> Bool {
            state.isSeedFieldFocused = false
            state.pasteSeed(content, using: wallet)
            return state.isSeedFieldFocused
        }
        XCTAssertTrue(pasteKeepsFocus("abandon ability able about"))
        XCTAssertEqual(state.seedEntry.index, 4)
        XCTAssertEqual(state.seedNotice?.message, SeedEntryCopy.pastePartial(4))
        var broken = vector
        broken[3] = "zzzz"
        XCTAssertTrue(pasteKeepsFocus(broken.joined(separator: " ")))
        XCTAssertEqual(state.seedEntry.index, 3)
        XCTAssertEqual(state.seedNotice?.message, SeedEntryCopy.pasteInvalid(at: 3))
        XCTAssertTrue(pasteKeepsFocus("https://mint.example"))
        XCTAssertEqual(state.seedNotice?.message, SeedEntryCopy.pasteUnusable)
    }

    func testRestoreMintInputPreservesSchemePathAndQuoteHandling() {
        XCTAssertEqual(RestoreFlowModel.normalizedMintURL(from: "  \"mint.example/path/\"  "), "https://mint.example/path")
        XCTAssertEqual(RestoreFlowModel.normalizedMintURL(from: "http://mint.example:8080/path/"), "http://mint.example:8080/path")
        XCTAssertEqual(RestoreFlowModel.normalizedMintURL(from: "https://mint.example/Path"), "https://mint.example/Path")
        XCTAssertNil(RestoreFlowModel.normalizedMintURL(from: "  "))
        XCTAssertNil(RestoreFlowModel.normalizedMintURL(from: "https://"))
    }

    func testRestoreMintInputRejectsAnotherSchemeInsteadOfReadingItAsAHost() {
        XCTAssertNil(RestoreFlowModel.normalizedMintURL(from: "ftp://nope"))
        XCTAssertNil(RestoreFlowModel.normalizedMintURL(from: "wss://mint.example"))
        XCTAssertEqual(RestoreFlowModel.normalizedMintURL(from: "HTTPS://mint.example/"), "HTTPS://mint.example")
        XCTAssertEqual(RestoreFlowModel.normalizedMintURL(from: "mint.example:3338"), "https://mint.example:3338")
    }

    func testRestoreMintInputRejectsAMistypedSchemeInsteadOfReadingItAsAHost() {
        // Without "://" these got https:// put in front, and the host read as "https".
        for typo in ["https:/mint.example", "https//mint.example", "HTTP:/mint.example", "https:mint.example"] {
            XCTAssertNil(RestoreFlowModel.normalizedMintURL(from: typo), typo)
        }
        XCTAssertTrue(MintURLIdentity.isMistypedSchemeHost("HTTPS"))
        XCTAssertFalse(MintURLIdentity.isMistypedSchemeHost("mint.example"))
        XCTAssertFalse(MintURLIdentity.isMistypedSchemeHost(nil))
    }
}

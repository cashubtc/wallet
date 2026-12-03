package com.cashu.me.Core.CDK

import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Models.PaymentMethodKind
import org.cashudevkit.Amount as CdkAmount
import org.cashudevkit.CurrencyUnit as CdkCurrencyUnit
import org.cashudevkit.MeltOptions as CdkMeltOptions
import org.cashudevkit.MeltMethodSettings as CdkMeltMethodSettings
import org.cashudevkit.MintMethodSettings as CdkMintMethodSettings
import org.cashudevkit.Nut04Settings as CdkNut04Settings
import org.cashudevkit.Nut05Settings as CdkNut05Settings
import org.cashudevkit.Nut29Settings as CdkNut29Settings
import org.cashudevkit.Nuts as CdkNuts
import org.cashudevkit.PaymentMethod as CdkPaymentMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NUT-04/05 rails keep their tri-state through the CDK → domain mapping:
 * Reported-empty stays empty; custom methods retain their unit and identity.
 */
class CdkMintMethodMappingTest {

    @Test
    fun amountlessBolt12MeltUsesEnteredAmountInMillisatoshis() {
        val options = meltOptionsForLightningRequest(
            decoded = PaymentRequestDecodeResult.Bolt12(amountSats = null, description = null),
            amountSats = 21L,
        )

        assertTrue(options is CdkMeltOptions.Amountless)
        assertEquals(21_000uL, (options as CdkMeltOptions.Amountless).amountMsat.value)
    }

    @Test
    fun amountlessBolt11MeltUsesEnteredAmountInMillisatoshis() {
        val options = meltOptionsForLightningRequest(
            decoded = PaymentRequestDecodeResult.Bolt11(amountSats = null, description = null),
            amountSats = 21L,
        )

        assertTrue(options is CdkMeltOptions.Amountless)
        assertEquals(21_000uL, (options as CdkMeltOptions.Amountless).amountMsat.value)
        assertEquals(
            null,
            meltOptionsForLightningRequest(
                decoded = PaymentRequestDecodeResult.Bolt11(amountSats = 2_500L, description = null),
                amountSats = 21L,
            ),
        )
    }

    @Test
    fun amountlessBolt11MeltFailsClosedUnlessAdvertisedTrueForSat() {
        fun reports(vararg methods: CdkMeltMethodSettings) =
            nuts(nut05Methods = methods.toList()).reportsAmountlessBolt11Melt()

        assertEquals(false, reports())
        assertEquals(false, reports(meltMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Sat, amountless = null)))
        assertEquals(false, reports(meltMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Sat, amountless = false)))
        assertEquals(false, reports(meltMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Usd, amountless = true)))
        assertEquals(false, reports(meltMethod(CdkPaymentMethod.Bolt12, CdkCurrencyUnit.Sat, amountless = true)))
        assertEquals(
            true,
            reports(
                meltMethod(CdkPaymentMethod.Bolt12, CdkCurrencyUnit.Sat),
                meltMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Sat, amountless = true),
            ),
        )
    }

    @Test
    fun amountCarryingBolt12DoesNotOverrideRequestAmount() {
        val options = meltOptionsForLightningRequest(
            decoded = PaymentRequestDecodeResult.Bolt12(amountSats = 21L, description = null),
            amountSats = 42L,
        )

        assertEquals(null, options)
    }

    @Test
    fun emptyNut04MethodListStaysReportedEmpty() {
        val nuts = nuts(nut04Methods = emptyList())

        assertTrue(nuts.reportedMintMethods().isEmpty())
    }

    @Test
    fun emptyNut05MethodListStaysReportedEmpty() {
        val nuts = nuts(nut05Methods = emptyList())

        assertTrue(nuts.reportedMeltMethods().isEmpty())
    }

    @Test
    fun mintMethodsAreDedupedAcrossUnitsAndSortedCanonically() {
        val nuts = nuts(
            nut04Methods = listOf(
                mintMethod(CdkPaymentMethod.Onchain, CdkCurrencyUnit.Sat),
                mintMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Sat),
                mintMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Usd),
                mintMethod(CdkPaymentMethod.Bolt12, CdkCurrencyUnit.Sat),
            ),
        )

        assertEquals(
            listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Bolt12, PaymentMethodKind.Onchain),
            nuts.reportedMintMethods(),
        )
    }

    @Test
    fun meltMethodsStaySatOnly() {
        val nuts = nuts(
            nut05Methods = listOf(
                meltMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Usd),
                meltMethod(CdkPaymentMethod.Bolt12, CdkCurrencyUnit.Sat),
            ),
        )

        assertEquals(listOf(PaymentMethodKind.Bolt12), nuts.reportedMeltMethods())
    }

    @Test
    fun customMethodsArePreservedWithoutSatoshiFiltering() {
        val nuts = nuts(
            nut04Methods = listOf(
                mintMethod(CdkPaymentMethod.Custom("branch"), CdkCurrencyUnit.Custom("bux")),
            ),
            nut05Methods = listOf(
                meltMethod(CdkPaymentMethod.Custom("branch"), CdkCurrencyUnit.Custom("bux")),
            ),
        )

        assertEquals(listOf(PaymentMethodKind.fromRaw("branch")), nuts.reportedMintMethods())
        assertEquals(listOf(PaymentMethodKind.fromRaw("branch")), nuts.reportedMeltMethods())
        assertEquals("bux", nuts.reportedMintSettings().single().unit)
        assertEquals("bux", nuts.reportedMeltSettings().single().unit)
    }

    @Test
    fun disabledDirectionsAndInvalidMethodsNeverFallBackToLightning() {
        val custom = mintMethod(CdkPaymentMethod.Custom("branch"), CdkCurrencyUnit.Custom("bux"))
        val valid = nuts(nut04Methods = listOf(custom, custom))
        assertEquals(1, valid.reportedMintSettings().size)
        assertTrue(valid.copy(nut04 = CdkNut04Settings(listOf(custom), true)).reportedMintSettings().isEmpty())
        assertTrue(valid.copy(nut05 = CdkNut05Settings(valid.nut05.methods, true)).reportedMeltSettings().isEmpty())
        assertTrue(nuts(nut04Methods = listOf(custom.copy(method = CdkPaymentMethod.Custom("../branch")))).reportedMintMethods().isEmpty())
    }

    @Test
    fun bolt12MintDescriptionFailsClosedUnlessAdvertisedTrue() {
        assertEquals(
            false,
            nuts(nut04Methods = emptyList()).reportsBolt12MintDescription(),
        )
        assertEquals(
            false,
            nuts(
                nut04Methods = listOf(
                    mintMethod(CdkPaymentMethod.Bolt12, CdkCurrencyUnit.Sat, description = null),
                ),
            ).reportsBolt12MintDescription(),
        )
        assertEquals(
            false,
            nuts(
                nut04Methods = listOf(
                    mintMethod(CdkPaymentMethod.Bolt12, CdkCurrencyUnit.Sat, description = false),
                ),
            ).reportsBolt12MintDescription(),
        )
        assertEquals(
            false,
            nuts(
                nut04Methods = listOf(
                    mintMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Sat, description = true),
                ),
            ).reportsBolt12MintDescription(),
        )
        assertEquals(
            true,
            nuts(
                nut04Methods = listOf(
                    mintMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Sat, description = false),
                    mintMethod(CdkPaymentMethod.Bolt12, CdkCurrencyUnit.Sat, description = true),
                ),
            ).reportsBolt12MintDescription(),
        )
        // Any bolt12 unit advertising true is enough.
        assertEquals(
            true,
            nuts(
                nut04Methods = listOf(
                    mintMethod(CdkPaymentMethod.Bolt12, CdkCurrencyUnit.Usd, description = false),
                    mintMethod(CdkPaymentMethod.Bolt12, CdkCurrencyUnit.Sat, description = true),
                ),
            ).reportsBolt12MintDescription(),
        )
    }

    @Test
    fun bolt11SatCapabilityRequiresThePair() {
        val capability = nuts(
            nut04Methods = listOf(
                mintMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Usd),
                mintMethod(CdkPaymentMethod.Bolt12, CdkCurrencyUnit.Sat),
            ),
        ).reportedBolt11SatCapability()

        // Bolt11 in another unit, or another rail in sat, is not the pair.
        assertEquals(false, capability.canMint)
        assertEquals(true, capability.canMelt)
    }

    @Test
    fun disabledNutTurnsTheDirectionOffEvenWhenListed() {
        val capability = nuts(mintingDisabled = true, meltingDisabled = true)
            .reportedBolt11SatCapability()

        assertEquals(false, capability.canMint)
        assertEquals(false, capability.canMelt)
    }

    @Test
    fun bolt11SatCapabilityKeepsTheSatLimitsNotAnotherUnits() {
        val capability = nuts(
            nut04Methods = listOf(
                mintMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Usd, min = 100, max = 200),
                mintMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Sat, min = 1, max = 500_000),
            ),
            nut05Methods = listOf(
                meltMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Sat, min = 10, max = 250_000),
            ),
        ).reportedBolt11SatCapability()

        assertEquals(1L, capability.mintMin)
        assertEquals(500_000L, capability.mintMax)
        assertEquals(10L, capability.meltMin)
        assertEquals(250_000L, capability.meltMax)
    }

    private fun mintMethod(
        method: CdkPaymentMethod,
        unit: CdkCurrencyUnit,
        description: Boolean? = null,
        min: Long? = null,
        max: Long? = null,
    ) =
        CdkMintMethodSettings(
            method = method,
            unit = unit,
            methodName = null,
            minAmount = min?.let { CdkAmount(it.toULong()) },
            maxAmount = max?.let { CdkAmount(it.toULong()) },
            description = description,
        )

    private fun meltMethod(
        method: CdkPaymentMethod,
        unit: CdkCurrencyUnit,
        amountless: Boolean? = null,
        min: Long? = null,
        max: Long? = null,
    ) =
        CdkMeltMethodSettings(
            method = method,
            unit = unit,
            methodName = null,
            minAmount = min?.let { CdkAmount(it.toULong()) },
            maxAmount = max?.let { CdkAmount(it.toULong()) },
            amountless = amountless,
        )

    private fun nuts(
        nut04Methods: List<CdkMintMethodSettings> = listOf(
            mintMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Sat),
        ),
        nut05Methods: List<CdkMeltMethodSettings> = listOf(
            meltMethod(CdkPaymentMethod.Bolt11, CdkCurrencyUnit.Sat),
        ),
        mintingDisabled: Boolean = false,
        meltingDisabled: Boolean = false,
    ) = CdkNuts(
        nut04 = CdkNut04Settings(methods = nut04Methods, disabled = mintingDisabled),
        nut05 = CdkNut05Settings(methods = nut05Methods, disabled = meltingDisabled),
        nut07Supported = false,
        nut08Supported = false,
        nut09Supported = false,
        nut10Supported = false,
        nut11Supported = false,
        nut12Supported = false,
        nut14Supported = false,
        nut20Supported = false,
        nut21 = null,
        nut22 = null,
        nut29 = CdkNut29Settings(maxBatchSize = null, methods = null),
        mintUnits = listOf(CdkCurrencyUnit.Sat),
        meltUnits = listOf(CdkCurrencyUnit.Sat),
    )
}

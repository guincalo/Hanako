package it.belloworld.mercurygram;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HanakoSponsoredAdsTest {
    @Test public void adFilteringStartsOnAndIsSeparateFromPremiumOffers() {
        MgAccountConfig account = new MgAccountConfig();
        assertTrue(account.hidePremiumPromo);
        assertTrue(account.hideSponsoredAds);

        account.hideSponsoredAds = false;
        account.hidePremiumPromo = false;
        assertFalse(account.hideSponsoredAds);
        assertTrue(new MgAccountConfig().hideSponsoredAds);
    }

    @Test public void reusingAnAccountSlotRestoresTheDefault() {
        MgAccountConfig account = new MgAccountConfig();
        account.hideSponsoredAds = false;
        account.reset();
        assertTrue(account.hideSponsoredAds);
    }
}

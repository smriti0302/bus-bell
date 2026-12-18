package app.busbell;

import android.app.Activity;
import android.content.Context;
import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.PurchasesUpdatedListener;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;
import java.util.Collections;
import java.util.List;

/**
 * The one-time "pro" purchase through Google Play. Create a one-time product with the ID "pro" in
 * Play Console. Outside a Play install (a sideloaded APK) nothing here works, and Pro stays as it was.
 */
class Store implements PurchasesUpdatedListener {
    static final String PRODUCT = "pro";

    private final Context context;
    private final Runnable changed;
    private final BillingClient client;
    private ProductDetails product;
    volatile String price = "";
    volatile boolean ready;

    Store(Context c, Runnable changed) {
        context = c.getApplicationContext();
        this.changed = changed;
        client = BillingClient.newBuilder(context)
            .setListener(this)
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .enableAutoServiceReconnection()
            .build();
        client.startConnection(new BillingClientStateListener() {
            @Override
            public void onBillingSetupFinished(BillingResult result) {
                if (result.getResponseCode() != BillingClient.BillingResponseCode.OK) return;
                ready = true;
                loadProduct();
                refresh(null);
            }

            @Override
            public void onBillingServiceDisconnected() {
                // Reconnects by itself on the next call.
            }
        });
    }

    private void loadProduct() {
        QueryProductDetailsParams params = QueryProductDetailsParams.newBuilder()
            .setProductList(Collections.singletonList(QueryProductDetailsParams.Product.newBuilder()
                .setProductId(PRODUCT)
                .setProductType(BillingClient.ProductType.INAPP)
                .build()))
            .build();
        client.queryProductDetailsAsync(params, (result, details) -> {
            for (ProductDetails d : details.getProductDetailsList()) {
                List<ProductDetails.OneTimePurchaseOfferDetails> offers = d.getOneTimePurchaseOfferDetailsList();
                if (offers == null || offers.isEmpty()) continue;
                product = d;
                price = offers.get(0).getFormattedPrice();
            }
            changed.run();
        });
    }

    /** Asks Google Play what this account owns. Also notices refunds. */
    void refresh(Runnable done) {
        if (!ready) {
            if (done != null) done.run();
            return;
        }
        QueryPurchasesParams params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build();
        client.queryPurchasesAsync(params, (result, purchases) -> {
            if (result.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                boolean owned = false;
                for (Purchase p : purchases) owned |= accept(p);
                setPaid(owned);
            }
            if (done != null) done.run();
        });
    }

    /** Returns an error message, or null when Google Play's payment sheet opened. */
    String buy(Activity activity) {
        if (product == null) return "Buying Pro works once Bus Bell is installed from Google Play.";
        List<ProductDetails.OneTimePurchaseOfferDetails> offers = product.getOneTimePurchaseOfferDetailsList();
        BillingFlowParams.ProductDetailsParams item = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(product)
            .setOfferToken(offers.get(0).getOfferToken())
            .build();
        BillingResult result = client.launchBillingFlow(activity,
            BillingFlowParams.newBuilder().setProductDetailsParamsList(Collections.singletonList(item)).build());
        if (result.getResponseCode() == BillingClient.BillingResponseCode.OK) return null;
        return "Google Play could not start the payment. " + result.getDebugMessage();
    }

    @Override
    public void onPurchasesUpdated(BillingResult result, List<Purchase> purchases) {
        int code = result.getResponseCode();
        if (code == BillingClient.BillingResponseCode.OK && purchases != null) {
            for (Purchase p : purchases) if (accept(p)) setPaid(true);
            changed.run();
        } else if (code == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
            refresh(changed);
        }
    }

    /** True for a completed Pro purchase. Google refunds purchases that are not acknowledged within 3 days. */
    private boolean accept(Purchase p) {
        if (!p.getProducts().contains(PRODUCT) || p.getPurchaseState() != Purchase.PurchaseState.PURCHASED) return false;
        if (!p.isAcknowledged()) {
            client.acknowledgePurchase(
                AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.getPurchaseToken()).build(), r -> {});
        }
        return true;
    }

    private void setPaid(boolean paid) {
        TrackerService.prefs(context).edit().putBoolean("paid", paid).apply();
    }
}

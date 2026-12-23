/*
 * Copyright 2013 two forty four a.m. LLC <http://www.twofortyfouram.com>
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in
 * compliance with the License. You may obtain a copy of the License at
 * <http://www.apache.org/licenses/LICENSE-2.0>
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is
 * distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and limitations under the License.
 */

package de.qspool.clementineremote.utils.bundle;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import de.qspool.clementineremote.App;
import de.qspool.clementineremote.SharedPreferencesKeys;

/**
 * Class for managing the {@link com.twofortyfouram.locale.Intent#EXTRA_BUNDLE} for this plug-in.
 */
public final class PluginBundleManager
{

    public static final String BUNDLE_EXTRA_INT_TYPE = "de.qspool.clementineremote.extra.TYPE"; //$NON-NLS-1$

    public static final String BUNDLE_EXTRA_STRING_IP = "de.qspool.clementineremote.extra.IP"; //$NON-NLS-1$

    public static final String BUNDLE_EXTRA_INT_PORT = "de.qspool.clementineremote.extra.PORT"; //$NON-NLS-1$

    public static final String BUNDLE_EXTRA_INT_AUTH = "de.qspool.clementineremote.extra.AUTH"; //$NON-NLS-1$

    /*
     * This extra is not strictly required, however it makes backward and forward compatibility significantly
     * easier. For example, suppose a bug is found in how some version of the plug-in stored its Bundle. By
     * having the version, the plug-in can better detect when such bugs occur.
     */
    public static final String BUNDLE_EXTRA_INT_VERSION_CODE =
            "de.qspool.clementineremote.extra.INT_VERSION_CODE"; //$NON-NLS-1$

    /**
     * Shows that the settings came from this app's Tasker screen, where the user chose them: any app
     * can send the broadcast that runs an action. Actions saved before this was added have none.
     */
    public static final String BUNDLE_EXTRA_STRING_SIGNATURE = "de.qspool.clementineremote.extra.SIGNATURE"; //$NON-NLS-1$

    /**
     * Method to verify the content of the bundle are correct.
     * <p>
     * This method will not mutate {@code bundle}.
     *
     * @param bundle bundle to verify. May be null, which will always return false.
     * @return true if the Bundle is valid, false if the bundle is invalid.
     */
    public static boolean isBundleValid(final Bundle bundle)
    {
        if (null == bundle)
        {
            return false;
        }

        /*
         * Make sure the expected extras exist
         */
        if (!bundle.containsKey(BUNDLE_EXTRA_INT_TYPE))
        {
            if (Constants.IS_LOGGABLE)
            {
                Log.e(Constants.LOG_TAG,
                      String.format("bundle must contain extra %s", BUNDLE_EXTRA_INT_TYPE)); //$NON-NLS-1$
            }
            return false;
        }
        if (!bundle.containsKey(BUNDLE_EXTRA_INT_VERSION_CODE))
        {
            if (Constants.IS_LOGGABLE)
            {
                Log.e(Constants.LOG_TAG,
                      String.format("bundle must contain extra %s", BUNDLE_EXTRA_INT_VERSION_CODE)); //$NON-NLS-1$
            }
            return false;
        }

        /*
         * Make sure the correct number of extras exist. Run this test after checking for specific Bundle
         * extras above so that the error message is more useful. (E.g. the caller will see what extras are
         * missing, rather than just a message that there is the wrong number).
         */
        final int expectedKeys = bundle.containsKey(BUNDLE_EXTRA_STRING_SIGNATURE) ? 6 : 5;
        if (expectedKeys != bundle.keySet().size())
        {
            if (Constants.IS_LOGGABLE)
            {
                Log.e(Constants.LOG_TAG,
                      String.format("bundle must contain %d keys, but currently contains %d keys: %s", expectedKeys, bundle.keySet().size(), bundle.keySet())); //$NON-NLS-1$
            }
            return false;
        }

        if (bundle.getInt(BUNDLE_EXTRA_INT_VERSION_CODE, 0) != bundle.getInt(BUNDLE_EXTRA_INT_VERSION_CODE, 1))
        {
            if (Constants.IS_LOGGABLE)
            {
                Log.e(Constants.LOG_TAG,
                      String.format("bundle extra %s appears to be the wrong type.  It must be an int", BUNDLE_EXTRA_INT_VERSION_CODE)); //$NON-NLS-1$
            }

            return false;
        }

        return true;
    }

    public static Bundle generateBundle(final Context context, final int type, final String ip, final int port, final int authCode)
    {
        final Bundle result = new Bundle();
        result.putInt(BUNDLE_EXTRA_INT_VERSION_CODE, Constants.getVersionCode(context));
        result.putInt(BUNDLE_EXTRA_INT_TYPE, type);
        result.putString(BUNDLE_EXTRA_STRING_IP, ip);
        result.putInt(BUNDLE_EXTRA_INT_PORT, port);
        result.putInt(BUNDLE_EXTRA_INT_AUTH, authCode);
        result.putString(BUNDLE_EXTRA_STRING_SIGNATURE, sign(type, ip, port, authCode));

        return result;
    }

    /**
     * Whether the bundle's settings are ones {@link #generateBundle} made on this phone.
     */
    public static boolean isSigned(final Bundle bundle)
    {
        final String signature = bundle.getString(BUNDLE_EXTRA_STRING_SIGNATURE);
        if (signature == null) {
            return false;
        }
        final String expected = sign(bundle.getInt(BUNDLE_EXTRA_INT_TYPE),
                bundle.getString(BUNDLE_EXTRA_STRING_IP), bundle.getInt(BUNDLE_EXTRA_INT_PORT),
                bundle.getInt(BUNDLE_EXTRA_INT_AUTH));
        return MessageDigest.isEqual(signature.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }

    private static String sign(final int type, final String ip, final int port, final int authCode)
    {
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey(), "HmacSHA256"));
            final String settings = type + "\n" + port + "\n" + authCode + "\n" + ip;
            return Base64.encodeToString(mac.doFinal(settings.getBytes(StandardCharsets.UTF_8)),
                    Base64.NO_WRAP);
        } catch (GeneralSecurityException e) {
            // Every Android has HmacSHA256.
            throw new IllegalStateException(e);
        }
    }

    private static synchronized byte[] signingKey()
    {
        final SharedPreferences prefs = App.getPreferences();
        final String saved = prefs.getString(SharedPreferencesKeys.SP_TASKER_KEY, null);
        if (saved != null) {
            return Base64.decode(saved, Base64.NO_WRAP);
        }
        final byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        prefs.edit().putString(SharedPreferencesKeys.SP_TASKER_KEY,
                Base64.encodeToString(key, Base64.NO_WRAP)).apply();
        return key;
    }

    /**
     * Private constructor prevents instantiation
     *
     * @throws UnsupportedOperationException because this class cannot be instantiated.
     */
    private PluginBundleManager()
    {
        throw new UnsupportedOperationException("This class is non-instantiable"); //$NON-NLS-1$
    }
}
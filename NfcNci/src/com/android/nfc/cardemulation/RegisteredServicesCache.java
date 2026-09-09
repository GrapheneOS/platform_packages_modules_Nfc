/*
 * Copyright (C) 2013 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.nfc.cardemulation;

import static android.nfc.cardemulation.CardEmulation.CATEGORY_OTHER;
import static android.nfc.cardemulation.CardEmulation.SET_SERVICE_ENABLED_STATUS_FAILURE_ALREADY_SET;
import static android.nfc.cardemulation.CardEmulation.SET_SERVICE_ENABLED_STATUS_FAILURE_INVALID_SERVICE;
import static android.nfc.cardemulation.CardEmulation.SET_SERVICE_ENABLED_STATUS_FAILURE_UNKNOWN_ERROR;
import static android.nfc.cardemulation.CardEmulation.SET_SERVICE_ENABLED_STATUS_OK;

import static com.android.nfc.module.flags.Flags.tapToX;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.ResolveInfoFlags;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.nfc.cardemulation.AidGroup;
import android.nfc.cardemulation.ApduServiceInfo;
import android.nfc.cardemulation.CardEmulation;
import android.nfc.cardemulation.HostApduService;
import android.nfc.cardemulation.OffHostApduService;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.UserHandle;
import android.os.UserManager;
import android.sysprop.NfcProperties;
import android.text.TextUtils;
import android.util.AtomicFile;
import android.util.Log;
import android.util.Pair;
import android.util.SparseArray;
import android.util.Xml;
import android.util.proto.ProtoOutputStream;

import androidx.annotation.VisibleForTesting;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.util.FastXmlSerializer;
import com.android.nfc.NfcInjector;
import com.android.nfc.NfcPermissions;
import com.android.nfc.NfcService;
import com.android.nfc.NfcStatsLog;
import com.android.nfc.R;
import com.android.nfc.Utils;
import com.android.nfc.cardemulation.util.NfcFileUtils;
import com.android.nfc.cardemulation.util.StatsdUtils;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlSerializer;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * This class is inspired by android.content.pm.RegisteredServicesCache That class was not re-used
 * because it doesn't support dynamically registering additional properties, but generates
 * everything from the manifest. Since we have some properties that are not in the manifest, it's
 * less suited.
 */
public class RegisteredServicesCache {
    static final String XML_INDENT_OUTPUT_FEATURE =
            "http://xmlpull.org/v1/doc/features.html#indent-output";
    static final String TAG = "NfcRegisteredServicesCache";
    static final String AID_XML_PATH = "dynamic_aids.xml";
    static final String OTHER_STATUS_PATH = "other_status.xml";
    static final String PACKAGE_DATA = "package";
    static final boolean DEBUG = NfcProperties.debug_enabled().orElse(true);
    static final boolean VDBG = NfcProperties.verbose_debug_enabled().orElse(false);

    final Context mContext;
    final AtomicReference<BroadcastReceiver> mReceiver;

    final Object mLock = new Object();

    // All variables below synchronized on mLock

    // mUserHandles holds the UserHandles of all the profiles that belong to current user
    @GuardedBy("mLock")
    List<UserHandle> mUserHandles;

    // mUserServices holds the card emulation services that are running for each user
    final SparseArray<UserServices> mUserServices = new SparseArray<UserServices>();
    final Callback mCallback;
    SettingsFile mDynamicSettingsFile;
    SettingsFile mOthersFile;
    final ServiceParser mServiceParser;
    final RoutingOptionManager mRoutingOptionManager;

    final Intent mHostApduServiceIntent = new Intent(HostApduService.SERVICE_INTERFACE);
    final Intent mOffHostApduServiceIntent = new Intent(OffHostApduService.SERVICE_INTERFACE);

    static final String DEFAULT_T4T_NFCEE_AID = "D2760000850101";

    public interface Callback {
        /** ServicesUpdated for specific userId. */
        void onServicesUpdated(
                int userId, List<ApduServiceInfo> services, boolean validateInstalled);
    }

    static class DynamicSettings {
        public final int uid;
        public final Map<String, Boolean> pollingLoopFilters = new HashMap<>();
        public final Map<String, Boolean> pollingLoopPatternFilters = new HashMap<>();
        public final HashMap<String, AidGroup> aidGroups = new HashMap<>();
        public String offHostSE;
        public String shouldDefaultToObserveModeStr;
        public String requireDeviceScreenOnStr;
        public String requireDeviceUnlockStr;

        DynamicSettings(int uid) {
            this.uid = uid;
        }
    }

    static class OtherServiceStatus {
        public final int uid;
        public boolean checked;

        OtherServiceStatus(int uid, boolean checked) {
            this.uid = uid;
            this.checked = checked;
        }
    }

    @VisibleForTesting
    static class UserServices {
        /** All services that have registered */
        final HashMap<ComponentName, ApduServiceInfo> services =
                new HashMap<>(); // Re-built at run-time

        final HashMap<ComponentName, DynamicSettings> dynamicSettings =
                new HashMap<>(); // In memory cache of dynamic settings
        final HashMap<ComponentName, OtherServiceStatus> others = new HashMap<>();
    }

    @VisibleForTesting
    static class SettingsFile {
        final AtomicFile mFile;

        SettingsFile(Context context, String path) {
            File dir = context.getFilesDir();
            mFile = new AtomicFile(new File(dir, path));
        }

        boolean exists() {
            return mFile.getBaseFile().exists();
        }

        InputStream openRead() throws FileNotFoundException {
            return mFile.openRead();
        }

        void delete() {
            mFile.delete();
        }

        FileOutputStream startWrite() throws IOException {
            return mFile.startWrite();
        }

        void finishWrite(FileOutputStream fileOutputStream) {
            mFile.finishWrite(fileOutputStream);
        }

        void failWrite(FileOutputStream fileOutputStream) {
            mFile.failWrite(fileOutputStream);
        }

        File getBaseFile() {
            return mFile.getBaseFile();
        }
    }

    @VisibleForTesting
    interface ServiceParser {
        ApduServiceInfo parseApduService(
                PackageManager packageManager, ResolveInfo resolveInfo, boolean onHost)
                throws XmlPullParserException, IOException;
    }

    private static class RealServiceParser implements ServiceParser {

        @Override
        public ApduServiceInfo parseApduService(
                PackageManager packageManager, ResolveInfo resolveInfo, boolean onHost)
                throws XmlPullParserException, IOException {
            return new ApduServiceInfo(packageManager, resolveInfo, onHost);
        }
    }

    private UserServices findOrCreateUserLocked(int userId) {
        UserServices services = mUserServices.get(userId);
        if (services == null) {
            services = new UserServices();
            mUserServices.put(userId, services);
        }
        return services;
    }

    private int getProfileParentId(Context context, int userId) {
        UserManager um = context.getSystemService(UserManager.class);
        if (um == null) {
            Log.e(TAG, "getProfileParentId: UserManager not available");
            return userId;
        }
        UserHandle uh = um.getProfileParent(UserHandle.of(userId));
        return uh == null ? userId : uh.getIdentifier();
    }

    private int getProfileParentId(int userId) {
        // Handle case where user context cannot be created
        Context userContext;
        try {
            userContext = mContext.createContextAsUser(UserHandle.of(userId), /* flags= */ 0);
        } catch (IllegalStateException e) {
            Log.e(TAG, "getProfileParentId: Cannot create context for user: " + userId);
            return userId; // Return original userId as fallback
        }
        return getProfileParentId(userContext, userId);
    }

    public RegisteredServicesCache(Context context, Callback callback) {
        this(
                context,
                callback,
                new SettingsFile(context, AID_XML_PATH),
                new SettingsFile(context, OTHER_STATUS_PATH),
                new RealServiceParser(),
                RoutingOptionManager.getInstance(),
                null);
    }

    public RegisteredServicesCache(
            Context context, Callback callback, com.android.nfc.NfcInjector nfcInjector) {
        this(
                context,
                callback,
                new SettingsFile(context, AID_XML_PATH),
                new SettingsFile(context, OTHER_STATUS_PATH),
                new RealServiceParser(),
                RoutingOptionManager.getInstance(),
                nfcInjector);
    }

    @VisibleForTesting
    RegisteredServicesCache(
            Context context, Callback callback, RoutingOptionManager routingOptionManager) {
        this(
                context,
                callback,
                new SettingsFile(context, AID_XML_PATH),
                new SettingsFile(context, OTHER_STATUS_PATH),
                new RealServiceParser(),
                routingOptionManager,
                null);
    }

    @VisibleForTesting
    RegisteredServicesCache(
            Context context,
            Callback callback,
            SettingsFile dynamicSettings,
            SettingsFile otherSettings,
            ServiceParser serviceParser,
            RoutingOptionManager routingOptionManager) {
        this(
                context,
                callback,
                dynamicSettings,
                otherSettings,
                serviceParser,
                routingOptionManager,
                null);
    }

    @VisibleForTesting
    RegisteredServicesCache(
            Context context,
            Callback callback,
            SettingsFile dynamicSettings,
            SettingsFile otherSettings,
            ServiceParser serviceParser,
            RoutingOptionManager routingOptionManager,
            com.android.nfc.NfcInjector nfcInjector) {
        mContext = context;
        mCallback = callback;
        mServiceParser = serviceParser;
        mRoutingOptionManager = routingOptionManager;

        refreshUserProfiles(false);

        final BroadcastReceiver receiver =
                new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        final int uid = intent.getIntExtra(Intent.EXTRA_UID, -1);
                        String action = intent.getAction();
                        if (VDBG) Log.d(TAG, "onReceive: Intent action=" + action);

                        if (mRoutingOptionManager.isRoutingTableOverridden()) {
                            if (DEBUG) {
                                Log.d(
                                        TAG,
                                        "onReceive: Routing table overridden. Skip"
                                                + " invalidateCache()");
                            }
                        }
                        if (uid == -1) return;
                        int userId = UserHandle.getUserHandleForUid(uid).getIdentifier();

                        int currentUser = ActivityManager.getCurrentUser();
                        if (currentUser != getProfileParentId(context, userId)) {
                            // Cache will automatically be updated on user switch
                            if (VDBG) {
                                Log.d(
                                        TAG,
                                        "onReceive: Ignoring package change intent from non-current"
                                                + " user");
                            }
                            return;
                        }
                        // If app not removed, check if the app has any valid CE services.
                        if (!Intent.ACTION_PACKAGE_REMOVED.equals(action)
                                && !Utils.hasCeServicesWithValidPermissions(
                                        mContext, intent, userId)) {
                            if (VDBG) {
                                Log.d(
                                        TAG,
                                        "onReceive: Ignoring package change intent from non-CE"
                                                + " app");
                            }
                            return;
                        }

                        boolean replaced =
                                intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                                        && (Intent.ACTION_PACKAGE_ADDED.equals(action)
                                                || Intent.ACTION_PACKAGE_REMOVED.equals(action));
                        if (!replaced) {
                            if (DEBUG) {
                                Uri uri = intent.getData();
                                String pkg = uri != null ? uri.getSchemeSpecificPart() : null;
                                Log.d(TAG, "onReceive: action=" + action + ", pkg=" + pkg);
                            }
                            if (Intent.ACTION_PACKAGE_CHANGED.equals(action)
                                    || Intent.ACTION_PACKAGE_ADDED.equals(action)
                                    || Intent.ACTION_PACKAGE_REPLACED.equals(action)) {

                                // Get old + new services for this user
                                List<ApduServiceInfo> oldList = getServices(userId);
                                List<ApduServiceInfo> newList =
                                        getInstalledServices(userId /* existing method */);

                                if (oldList != null
                                        && newList != null
                                        && isSameServices(oldList, newList)) {
                                    if (DEBUG) {
                                        Log.d(
                                                TAG,
                                                "onReceive: CE services unchanged "
                                                        + "→ skipping invalidateCache()");
                                    }
                                    return;
                                }
                            }
                            if (Intent.ACTION_PACKAGE_REMOVED.equals(action)) {
                                invalidateCache(
                                        UserHandle.getUserHandleForUid(uid).getIdentifier(), true);
                            } else {
                                invalidateCache(
                                        UserHandle.getUserHandleForUid(uid).getIdentifier(), false);
                            }
                        } else {
                            if (VDBG) {
                                Log.d(
                                        TAG,
                                        "onReceive: Ignoring package intent due to package "
                                                + "being replaced");
                            }
                        }
                    }
                };
        mReceiver = new AtomicReference<BroadcastReceiver>(receiver);

        IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        intentFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        intentFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        intentFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        intentFilter.addAction(Intent.ACTION_PACKAGE_FIRST_LAUNCH);
        intentFilter.addAction(Intent.ACTION_PACKAGE_RESTARTED);
        intentFilter.addDataScheme(PACKAGE_DATA);
        Handler handler = nfcInjector != null ? nfcInjector.getBroadcastHandler() : null;
        if (handler == null) {
            handler = new Handler(Looper.getMainLooper());
        }
        mContext.registerReceiverForAllUsers(mReceiver.get(), intentFilter, null, handler);

        // Register for events related to sdcard operations
        IntentFilter sdFilter = new IntentFilter();
        sdFilter.addAction(Intent.ACTION_EXTERNAL_APPLICATIONS_AVAILABLE);
        sdFilter.addAction(Intent.ACTION_EXTERNAL_APPLICATIONS_UNAVAILABLE);
        mContext.registerReceiverForAllUsers(mReceiver.get(), sdFilter, null, handler);

        IntentFilter localeChangedFilter = new IntentFilter(Intent.ACTION_LOCALE_CHANGED);
        mContext.registerReceiverForAllUsers(
                new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        onLocaleChanged();
                    }
                },
                localeChangedFilter,
                null,
                handler);

        mDynamicSettingsFile = dynamicSettings;
        mOthersFile = otherSettings;
    }

    void initialize() {
        List<UserHandle> userHandlesCopy;
        synchronized (mLock) {
            readDynamicSettingsLocked();
            readOthersLocked();
            userHandlesCopy = new ArrayList<>(mUserHandles);
        }
        if (NfcInjector.getInstance().isBootCompleted()) {
            for (UserHandle uh : userHandlesCopy) {
                invalidateCache(uh.getIdentifier(), false);
            }
        }
    }

    public void onBootCompleted() {
        refreshUserProfiles(true);
    }

    public void onUserSwitched() {
        refreshUserProfiles(true);
    }

    public void onManagedProfileChanged() {
        refreshUserProfiles(true);
    }

    public void onLocaleChanged() {
        refreshUserProfiles(true);
    }

    void migrateFromCe(Context ceContext) {
        File ceFilesDir = ceContext.getFilesDir();
        File deFilesDir = mContext.getFilesDir();
        if (NfcFileUtils.isEmptyDir(ceFilesDir)) {
            Log.d(TAG, "migrateFromCe: Nothing to migrate from CE data");
            return;
        }
        if (NfcFileUtils.moveFiles(ceFilesDir, deFilesDir) < 0) {
            Log.e(
                    TAG,
                    "migrateFromCe: Failed to move directory from "
                            + ceFilesDir
                            + " to "
                            + deFilesDir);
            return;
        }
        Log.i(
                TAG,
                "migrateFromCe: Moved directory from "
                        + ceFilesDir
                        + " to "
                        + deFilesDir
                        + ". Reinitializing cache.");
        mDynamicSettingsFile = new SettingsFile(mContext, AID_XML_PATH);
        mOthersFile = new SettingsFile(mContext, OTHER_STATUS_PATH);
    }

    public void migrateSettingsFilesFromCe(Context ceContext) {
        synchronized (mLock) {
            migrateFromCe(ceContext);
        }
        initialize();
    }

    private void refreshUserProfiles(boolean invalidateCache) {
        List<UserHandle> userHandlesCopy;
        synchronized (mLock) {
            // Get UserManager for current user - handle case where context creation fails
            UserManager um;
            try {
                um =
                        mContext.createContextAsUser(
                                        UserHandle.of(ActivityManager.getCurrentUser()),
                                        /* flags= */ 0)
                                .getSystemService(UserManager.class);
            } catch (IllegalStateException e) {
                Log.e(
                        TAG,
                        "refreshUserProfiles: Cannot create context for current user: "
                                + ActivityManager.getCurrentUser());
                return;
            }
            if (um == null) {
                Log.e(
                        TAG,
                        "refreshUserProfiles: UserManager not available, "
                                + "fallback to current user");
                mUserHandles = new ArrayList<>();
                mUserHandles.add(UserHandle.of(ActivityManager.getCurrentUser()));
            } else {
                mUserHandles = um.getEnabledProfiles();
                List<UserHandle> removeUserHandles = new ArrayList<UserHandle>();

                for (UserHandle uh : mUserHandles) {
                    if (um.isQuietModeEnabled(uh)) {
                        removeUserHandles.add(uh);
                    }
                }
                mUserHandles.removeAll(removeUserHandles);
            }
            userHandlesCopy = new ArrayList<>(mUserHandles);
        }
        if (invalidateCache) {
            for (UserHandle uh : userHandlesCopy) {
                invalidateCache(uh.getIdentifier(), false);
            }
        }
    }

    void dump(List<ApduServiceInfo> services) {
        for (ApduServiceInfo service : services) {
            if (DEBUG) Log.d(TAG, "invalidateCache: " + service.toString());
        }
    }

    void dump(ArrayList<ComponentName> services) {
        for (ComponentName service : services) {
            if (DEBUG) Log.d(TAG, "invalidateOther: " + service.toString());
        }
    }

    boolean containsServiceLocked(ArrayList<ApduServiceInfo> services, ComponentName serviceName) {
        for (ApduServiceInfo service : services) {
            if (service.getComponent().equals(serviceName)) return true;
        }
        return false;
    }

    public boolean hasService(int userId, ComponentName service) {
        return getService(userId, service) != null;
    }

    public ApduServiceInfo getService(int userId, ComponentName service) {
        synchronized (mLock) {
            UserServices userServices = findOrCreateUserLocked(userId);
            return userServices.services.get(service);
        }
    }

    public List<ApduServiceInfo> getServices(int userId) {
        final ArrayList<ApduServiceInfo> services = new ArrayList<ApduServiceInfo>();
        synchronized (mLock) {
            UserServices userServices = findOrCreateUserLocked(userId);
            if (DEBUG) {
                Log.d(TAG, "getServices: Nb services found=" + userServices.services.size());
            }
            services.addAll(userServices.services.values());
        }
        return services;
    }

    public List<ApduServiceInfo> getServicesForCategory(int userId, String category) {
        final ArrayList<ApduServiceInfo> services = new ArrayList<ApduServiceInfo>();
        synchronized (mLock) {
            UserServices userServices = findOrCreateUserLocked(userId);
            for (ApduServiceInfo service : userServices.services.values()) {
                if (service.hasCategory(category)) services.add(service);
            }
        }
        if (DEBUG) {
            Log.d(
                    TAG,
                    "getServicesForCategory: found "
                            + services.size()
                            + " services for category "
                            + category);
        }
        return services;
    }

    private boolean isWear() {
        return mContext.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH);
    }

    private boolean declaresAidOrPrefix(ApduServiceInfo service, String targetAid) {
        if (service == null || targetAid == null) {
            return false;
        }
        String target = targetAid.toUpperCase(Locale.ROOT);

        for (String registeredAid : service.getAids()) {
            if (target.equals(registeredAid.toUpperCase(Locale.ROOT))) {
                return true;
            }
        }

        for (String prefixAid : service.getPrefixAids()) {
            if (prefixAid.isEmpty()) {
                continue;
            }
            String prefix = prefixAid.substring(0, prefixAid.length() - 1);
            if (target.startsWith(prefix.toUpperCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private boolean isPaymentAid(String targetAid) {
        if (targetAid == null) {
            return false;
        }
        if (NfcService.getInstance() != null) {
            return NfcService.getInstance().isPaymentAid(targetAid);
        }
        return false;
    }

    private boolean declaresPaymentAid(ApduServiceInfo service) {
        if (service == null) {
            return false;
        }
        List<String> aids = service.getAids();
        if (aids != null) {
            for (String registeredAid : aids) {
                if (isPaymentAid(registeredAid)) {
                    return true;
                }
            }
        }
        List<String> prefixAids = service.getPrefixAids();
        if (prefixAids != null) {
            for (String prefixAid : prefixAids) {
                if (prefixAid.isEmpty()) {
                    continue;
                }
                String prefix = prefixAid;
                if (prefix.endsWith("*")) {
                    prefix = prefix.substring(0, prefix.length() - 1);
                }
                if (isPaymentAid(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean containsPaymentAid(List<String> aids) {
        if (aids == null) {
            return false;
        }
        for (String aid : aids) {
            if (isPaymentAid(aid)) {
                return true;
            }
        }
        return false;
    }

    ArrayList<ApduServiceInfo> getInstalledServices(int userId) {
        PackageManager pm;
        Context userContext = null;
        try {
            userContext = mContext.createPackageContextAsUser("android", 0, UserHandle.of(userId));
        } catch (Exception e) {
            Log.w(
                    TAG,
                    "createPackageContextAsUser failed for user: "
                            + userId
                            + ", falling back to createContextAsUser",
                    e);
        }

        if (userContext == null) {
            try {
                userContext = mContext.createContextAsUser(UserHandle.of(userId), 0);
            } catch (IllegalStateException e) {
                Log.e(
                        TAG,
                        "getInstalledServices: Cannot create context for user: "
                                + userId
                                + " - package not available for this user profile");
                return new ArrayList<ApduServiceInfo>();
            } catch (Exception e) {
                Log.e(
                        TAG,
                        "getInstalledServices: Failed to create fallback context for user: "
                                + userId,
                        e);
                return new ArrayList<ApduServiceInfo>();
            }
        }

        try {
            pm = userContext.getPackageManager();
        } catch (Exception e) {
            Log.e(TAG, "getInstalledServices: Failed to get PackageManager for user: " + userId, e);
            return new ArrayList<ApduServiceInfo>();
        }

        ArrayList<ApduServiceInfo> validServices = new ArrayList<ApduServiceInfo>();
        ResolveInfoFlags resolveInfoFlags = null;

        resolveInfoFlags =
                ResolveInfoFlags.of(
                        PackageManager.GET_META_DATA
                                | PackageManager.MATCH_DIRECT_BOOT_AWARE
                                | PackageManager.MATCH_DIRECT_BOOT_UNAWARE);
        List<ResolveInfo> resolvedServices =
                new ArrayList<>(
                        pm.queryIntentServicesAsUser(
                                mHostApduServiceIntent, resolveInfoFlags, UserHandle.of(userId)));
        List<ResolveInfo> resolvedOffHostServices =
                pm.queryIntentServicesAsUser(
                        mOffHostApduServiceIntent, resolveInfoFlags, UserHandle.of(userId));
        resolvedServices.addAll(resolvedOffHostServices);

        for (ResolveInfo resolvedService : resolvedServices) {
            try {
                boolean onHost = !resolvedOffHostServices.contains(resolvedService);
                ServiceInfo si = resolvedService.serviceInfo;
                ComponentName componentName = new ComponentName(si.packageName, si.name);
                // Check if the package exported the service in manifest
                if (!si.exported) {
                    Log.e(
                            TAG,
                            "getInstalledServices: Skipping application component "
                                    + componentName
                                    + ": it must configured as exported");
                    continue;
                }
                // Check if the package holds the NFC permission
                if (pm.checkPermission(android.Manifest.permission.NFC, si.packageName)
                        != PackageManager.PERMISSION_GRANTED) {
                    Log.e(
                            TAG,
                            "getInstalledServices: Skipping application component "
                                    + componentName
                                    + ": it must request the permission "
                                    + android.Manifest.permission.NFC);
                    continue;
                }
                if (!android.Manifest.permission.BIND_NFC_SERVICE.equals(si.permission)) {
                    Log.e(
                            TAG,
                            "getInstalledServices: Skipping APDU service "
                                    + componentName
                                    + ": it does not require the permission "
                                    + android.Manifest.permission.BIND_NFC_SERVICE);
                    continue;
                }
                ApduServiceInfo service =
                        mServiceParser.parseApduService(pm, resolvedService, onHost);

                // Check if the package declares GestureExchangeAid with permission
                if (tapToX() && declaresAidOrPrefix(service, NfcService.GESTURE_EXCHANGE_AID)) {
                    if (pm.checkPermission(
                                    android.Manifest.permission.PERFORM_GESTURE_EXCHANGE,
                                    si.packageName)
                            != PackageManager.PERMISSION_GRANTED) {
                        Log.e(
                                TAG,
                                "getInstalledServices: Skipping application component "
                                        + componentName
                                        + ": it must request the permission "
                                        + android.Manifest.permission.PERFORM_GESTURE_EXCHANGE);
                        continue;
                    }
                }

                // TODO: b/537522251 Add app compat or targetSdk check to provide apps time to
                // adjust to the new behavior.
                // Check if the package declares payment AIDs with permission
                if (com.android.nfc.module.flags.Flags.nfcPaymentAidPermissions()
                        && declaresPaymentAid(service)) {
                    if (pm.checkPermission(NfcPermissions.NFC_PAYMENT_AID_CE, si.packageName)
                            != PackageManager.PERMISSION_GRANTED) {
                        Log.e(
                                TAG,
                                "getInstalledServices: Skipping application component "
                                        + componentName
                                        + ": it must request the permission "
                                        + NfcPermissions.NFC_PAYMENT_AID_CE
                                        + " to register payment AIDs");
                        continue;
                    }
                }
                if (service != null) {
                    validServices.add(service);
                }
            } catch (XmlPullParserException e) {
                Log.w(
                        TAG,
                        "getInstalledServices: Unable to load component info "
                                + resolvedService.toString(),
                        e);
            } catch (IOException e) {
                Log.w(
                        TAG,
                        "getInstalledServices: Unable to load component info "
                                + resolvedService.toString(),
                        e);
            } catch (IndexOutOfBoundsException e) {
                Log.e(
                        TAG,
                        "getInstalledServices: Failed to parse service "
                                + resolvedService.toString(),
                        e);
            }
        }

        // Get UserManager for checking profile type
        UserManager um = userContext.getSystemService(UserManager.class);
        boolean isManagedProfile = false;
        boolean isCloneProfile = false;
        boolean isPrivateProfile = false;
        if (um != null) {
            try {
                isManagedProfile = um.isManagedProfile(userId);
                isCloneProfile = um.isCloneProfile();
                isPrivateProfile = um.isPrivateProfile();
            } catch (Exception e) {
                Log.e(TAG, "getInstalledServices: Error calling UserManager", e);
            }
        } else {
            Log.e(TAG, "getInstalledServices: UserManager not available");
        }
        // Add NDEF-NFCEE AID - Only if NDEF-NFCEE feature supported
        // And only for user 0 to avoid adding several times (if multiple profiles)
        if (!isManagedProfile
                && !isCloneProfile
                && !isPrivateProfile
                && NfcService.getInstance().isNdefNfceefeatureEnabled()) {
            ResolveInfo ndefNfceeAppInfo = new ResolveInfo();
            ndefNfceeAppInfo.resolvePackageName = "NdefNfceeAidRoute";
            ndefNfceeAppInfo.serviceInfo = new ServiceInfo();
            ndefNfceeAppInfo.serviceInfo.packageName = "com.android.nfc.ndef_nfcee";
            ndefNfceeAppInfo.serviceInfo.name = "com.android.nfc.ndef_nfcee.NdefNfceeService";
            ndefNfceeAppInfo.serviceInfo.applicationInfo = new ApplicationInfo();
            List<String> ndefNfceeAid = new ArrayList<String>();
            String t4tNfceeAid = NfcService.getInstance().getT4tNfceeAid();
            if (t4tNfceeAid == null) {
                t4tNfceeAid = DEFAULT_T4T_NFCEE_AID;
            }
            Log.d(TAG, "getNdefNfceeAid: " + t4tNfceeAid);
            ndefNfceeAid.add(t4tNfceeAid);
            AidGroup ndefNfceeAidGroup = new AidGroup(ndefNfceeAid, CATEGORY_OTHER);
            ArrayList<AidGroup> ndefNfceeAidStaticGroups = new ArrayList<>();
            ndefNfceeAidStaticGroups.add(ndefNfceeAidGroup);
            ArrayList<AidGroup> ndefNfceeAidDynamicGroups = new ArrayList<>();
            ApduServiceInfo ndefNfceeAidService =
                    new ApduServiceInfo(
                            ndefNfceeAppInfo,
                            false,
                            mContext.getResources()
                                    .getString(R.string.device_ndef_nfcee_service_name),
                            ndefNfceeAidStaticGroups,
                            ndefNfceeAidDynamicGroups,
                            false,
                            0,
                            userId,
                            mContext.getResources()
                                    .getString(R.string.device_ndef_nfcee_service_name),
                            RoutingOptionManager.SE_NDEF_NFCEE,
                            RoutingOptionManager.SE_NDEF_NFCEE);
            validServices.add(ndefNfceeAidService);
        }

        return validServices;
    }

    /** invalidateCache for specific userId. */
    public void invalidateCache(int userId, boolean validateInstalled) {
        if (DEBUG) {
            Log.d(TAG, "invalidateCache");
        }

        final ArrayList<ApduServiceInfo> validServices = getInstalledServices(userId);
        if (validServices == null) {
            return;
        }
        ArrayList<ApduServiceInfo> toBeAdded = new ArrayList<>();
        ArrayList<ApduServiceInfo> toBeRemoved = new ArrayList<>();
        synchronized (mLock) {
            UserServices userServices = findOrCreateUserLocked(userId);

            // Find removed services
            Iterator<Map.Entry<ComponentName, ApduServiceInfo>> it =
                    userServices.services.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<ComponentName, ApduServiceInfo> entry =
                        (Map.Entry<ComponentName, ApduServiceInfo>) it.next();
                if (!containsServiceLocked(validServices, entry.getKey())) {
                    toBeRemoved.add(entry.getValue());
                    it.remove();
                }
            }
            for (ApduServiceInfo service : validServices) {
                toBeAdded.add(service);
                userServices.services.put(service.getComponent(), service);
            }

            // Apply dynamic settings mappings
            ArrayList<ComponentName> toBeRemovedComponent = new ArrayList<ComponentName>();
            for (Map.Entry<ComponentName, DynamicSettings> entry :
                    userServices.dynamicSettings.entrySet()) {
                // Verify component / uid match
                ComponentName component = entry.getKey();
                DynamicSettings dynamicSettings = entry.getValue();
                ApduServiceInfo serviceInfo = userServices.services.get(component);
                if (serviceInfo == null) {
                    toBeRemovedComponent.add(component);
                    continue;
                } else {
                    for (AidGroup group : dynamicSettings.aidGroups.values()) {
                        serviceInfo.setDynamicAidGroup(group);
                    }
                    for (Map.Entry<String, Boolean> filter :
                            dynamicSettings.pollingLoopFilters.entrySet()) {
                        serviceInfo.addPollingLoopFilter(filter.getKey(), filter.getValue());
                    }
                    for (Map.Entry<String, Boolean> filter :
                            dynamicSettings.pollingLoopPatternFilters.entrySet()) {
                        serviceInfo.addPollingLoopPatternFilter(filter.getKey(), filter.getValue());
                    }
                    if (dynamicSettings.offHostSE != null) {
                        serviceInfo.setOffHostSecureElement(dynamicSettings.offHostSE);
                    }
                    if (dynamicSettings.shouldDefaultToObserveModeStr != null) {
                        serviceInfo.setShouldDefaultToObserveMode(
                                convertValueToBoolean(
                                        dynamicSettings.shouldDefaultToObserveModeStr, false));
                    }
                    if (dynamicSettings.requireDeviceScreenOnStr != null
                            && android.nfc.Flags.screenStateAttributeToggle()) {
                        serviceInfo.setRequiresScreenOn(
                                convertValueToBoolean(
                                        dynamicSettings.requireDeviceScreenOnStr,
                                        serviceInfo.requiresScreenOn()));
                    }
                    if (dynamicSettings.requireDeviceUnlockStr != null
                            && android.nfc.Flags.screenStateAttributeToggle()) {
                        serviceInfo.setRequiresUnlock(
                                convertValueToBoolean(
                                        dynamicSettings.requireDeviceUnlockStr,
                                        serviceInfo.requiresUnlock()));
                    }
                }
            }
            if (toBeRemoved.size() > 0) {
                for (ComponentName component : toBeRemovedComponent) {
                    Log.d(TAG, "invalidateCache: Removing dynamic AIDs registered by " + component);
                    userServices.dynamicSettings.remove(component);
                }
                // Persist to filesystem
                writeDynamicSettingsLocked();
            }
        }

        List<ApduServiceInfo> otherServices =
                getServicesForCategory(userId, CardEmulation.CATEGORY_OTHER);
        invalidateOther(userId, otherServices);

        mCallback.onServicesUpdated(
                userId, Collections.unmodifiableList(validServices), validateInstalled);
        if (VDBG) {
            Log.i(TAG, "invalidateCache: Services => ");
            dump(validServices);
        } else {
            // dump only new services added or removed
            if (toBeAdded.size() > 0) {
                Log.i(TAG, "invalidateCache: New Services => ");
                dump(toBeAdded);
            }
            if (toBeRemoved.size() > 0) {
                Log.i(TAG, "invalidateCache: Removed Services => ");
                dump(toBeRemoved);
            }
        }
    }

    private void invalidateOther(int userId, List<ApduServiceInfo> validOtherServices) {
        Log.d(TAG, "invalidateOther : userId=" + userId);
        ArrayList<ComponentName> toBeAdded = new ArrayList<>();
        ArrayList<ComponentName> toBeRemoved = new ArrayList<>();
        // remove services
        synchronized (mLock) {
            UserServices userServices = findOrCreateUserLocked(userId);
            boolean needToWrite = false;
            Iterator<Map.Entry<ComponentName, OtherServiceStatus>> it =
                    userServices.others.entrySet().iterator();

            while (it.hasNext()) {
                Map.Entry<ComponentName, OtherServiceStatus> entry = it.next();
                if (!containsServiceLocked(
                                (ArrayList<ApduServiceInfo>) validOtherServices, entry.getKey())
                        && !userServices.services.containsKey(entry.getKey())) {
                    toBeRemoved.add(entry.getKey());
                    needToWrite = true;
                    it.remove();
                }
            }

            Context userContext;
            try {
                userContext =
                        mContext.createContextAsUser(
                                UserHandle.of(ActivityManager.getCurrentUser()), /* flags= */ 0);
            } catch (IllegalStateException e) {
                Log.e(TAG, "invalidateOther: Could not create user context", e);
                return;
            }
            UserManager um = userContext.getSystemService(UserManager.class);
            boolean isManagedProfile = false;
            if (um != null) {
                isManagedProfile = um.isManagedProfile(userId);
            } else {
                Log.e(TAG, "invalidateOther: UserManager not available");
            }
            Log.i(
                    TAG,
                    "invalidateOther: current user: "
                            + ActivityManager.getCurrentUser()
                            + ", is managed profile : "
                            + isManagedProfile);
            boolean isChecked = true;
            if (NfcInjector.getInstance()
                    .getDeviceConfigFacade()
                    .getCeDisableOtherServicesOnManagedProfiles()) {
                isChecked = !(isManagedProfile);
            }
            for (ApduServiceInfo service : validOtherServices) {
                if (VDBG) {
                    Log.d(
                            TAG,
                            "invalidateOther: update valid otherService: "
                                    + service.getComponent()
                                    + " AIDs: "
                                    + service.getAids());
                }
                if (!service.hasCategory(CardEmulation.CATEGORY_OTHER)) {
                    Log.e(TAG, "invalidateOther: service does not have other category");
                    continue;
                }

                ComponentName component = service.getComponent();
                OtherServiceStatus status = userServices.others.get(component);

                if (status == null) {
                    toBeAdded.add(service.getComponent());
                    status = new OtherServiceStatus(service.getUid(), isChecked);
                    needToWrite = true;
                }
                service.setCategoryOtherServiceEnabled(status.checked);
                userServices.others.put(component, status);
            }

            if (needToWrite) {
                writeOthersLocked();
            }
        }
        if (VDBG) {
            Log.i(TAG, "invalidateOther: Services => ");
            dump(validOtherServices);
        } else {
            // dump only new services added or removed
            if (toBeAdded.size() > 0) {
                Log.i(TAG, "invalidateOther: New Services => ");
                dump(toBeAdded);
            }
            if (toBeRemoved.size() > 0) {
                Log.i(TAG, "invalidateOther: Removed Services => ");
                dump(toBeRemoved);
            }
        }
    }

    private static final boolean convertValueToBoolean(CharSequence value, boolean defaultValue) {
        boolean result = false;

        if (TextUtils.isEmpty(value)) {
            return defaultValue;
        }

        if (value.equals("1") || value.equals("true") || value.equals("TRUE")) result = true;

        return result;
    }

    @VisibleForTesting
    static Map<Integer, List<Pair<ComponentName, DynamicSettings>>> readDynamicSettingsFromFile(
            SettingsFile settingsFile) {
        Log.d(TAG, "readDynamicSettingsFromFile");
        Map<Integer, List<Pair<ComponentName, DynamicSettings>>> readSettingsMap = new HashMap<>();
        InputStream fis = null;
        try {
            if (!settingsFile.exists()) {
                Log.d(TAG, "readDynamicSettingsFromFile: Dynamic AIDs file does not exist");
                return new HashMap<>();
            }
            fis = settingsFile.openRead();
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(fis, null);
            int eventType = parser.getEventType();
            while (eventType != XmlPullParser.START_TAG
                    && eventType != XmlPullParser.END_DOCUMENT) {
                eventType = parser.next();
            }
            String tagName = parser.getName();
            if ("services".equals(tagName)) {
                boolean inService = false;
                ComponentName currentComponent = null;
                int currentUid = -1;
                String currentOffHostSE = null;
                String shouldDefaultToObserveModeStr = null;
                String requireDeviceScreenOnStr = null;
                String requireDeviceUnlockStr = null;
                ArrayList<AidGroup> currentGroups = new ArrayList<AidGroup>();
                Map<String, Boolean> plFilters = new HashMap<>();
                Map<String, Boolean> plPatternFilters = new HashMap<>();
                while (eventType != XmlPullParser.END_DOCUMENT) {
                    tagName = parser.getName();
                    if (eventType == XmlPullParser.START_TAG) {
                        if ("service".equals(tagName) && parser.getDepth() == 2) {
                            String compString = parser.getAttributeValue(null, "component");
                            String uidString = parser.getAttributeValue(null, "uid");
                            String offHostString = parser.getAttributeValue(null, "offHostSE");
                            shouldDefaultToObserveModeStr =
                                    parser.getAttributeValue(null, "shouldDefaultToObserveMode");
                            requireDeviceScreenOnStr =
                                    parser.getAttributeValue(null, "requireDeviceScreenOn");
                            requireDeviceUnlockStr =
                                    parser.getAttributeValue(null, "requireDeviceUnlock");
                            if (compString == null || uidString == null) {
                                Log.e(
                                        TAG,
                                        "readDynamicSettingsFromFile: Invalid service attributes");
                            } else {
                                try {
                                    currentUid = Integer.parseInt(uidString);
                                    currentComponent =
                                            ComponentName.unflattenFromString(compString);
                                    currentOffHostSE = offHostString;
                                    inService = true;
                                } catch (NumberFormatException e) {
                                    Log.e(
                                            TAG,
                                            "readDynamicSettingsFromFile: "
                                                    + "Could not parse service uid");
                                }
                            }
                        }
                        if ("aid-group".equals(tagName) && parser.getDepth() == 3 && inService) {
                            AidGroup group = AidGroup.createFromXml(parser);
                            if (group != null) {
                                currentGroups.add(group);
                            } else {
                                Log.e(
                                        TAG,
                                        "readDynamicSettingsFromFile: Could not parse AID group");
                            }
                        }
                        if ("pl_filter".equals(tagName) && parser.getDepth() == 4 && inService) {
                            String filter = parser.getAttributeValue(null, "value");
                            String autoTransact = parser.getAttributeValue(null, "auto_transact");
                            plFilters.put(filter, Boolean.parseBoolean(autoTransact));
                        }
                        if ("pl_pattern_filter".equals(tagName)
                                && parser.getDepth() == 4
                                && inService) {
                            String pattern = parser.getAttributeValue(null, "value");
                            String autoTransact = parser.getAttributeValue(null, "auto_transact");
                            plPatternFilters.put(pattern, Boolean.parseBoolean(autoTransact));
                        }
                    } else if (eventType == XmlPullParser.END_TAG) {
                        if ("service".equals(tagName)) {
                            // See if we have a valid service
                            if (currentComponent != null
                                    && currentUid >= 0
                                    && (currentGroups.size() > 0 || currentOffHostSE != null)) {
                                final int userId =
                                        UserHandle.getUserHandleForUid(currentUid).getIdentifier();
                                Log.d(TAG, "readDynamicSettingsFromFile: ## user id - " + userId);
                                DynamicSettings dynSettings = new DynamicSettings(currentUid);
                                for (AidGroup group : currentGroups) {
                                    dynSettings.aidGroups.put(group.getCategory(), group);
                                }
                                dynSettings.pollingLoopFilters.putAll(plFilters);
                                dynSettings.pollingLoopPatternFilters.putAll(plPatternFilters);
                                dynSettings.offHostSE = currentOffHostSE;
                                dynSettings.shouldDefaultToObserveModeStr =
                                        shouldDefaultToObserveModeStr;
                                dynSettings.requireDeviceScreenOnStr = requireDeviceScreenOnStr;
                                dynSettings.requireDeviceUnlockStr = requireDeviceUnlockStr;
                                if (!readSettingsMap.containsKey(userId)) {
                                    readSettingsMap.put(userId, new ArrayList<>());
                                }
                                readSettingsMap
                                        .get(userId)
                                        .add(new Pair<>(currentComponent, dynSettings));
                            }
                            currentUid = -1;
                            currentComponent = null;
                            plFilters.clear();
                            plPatternFilters.clear();
                            currentGroups.clear();
                            inService = false;
                            currentOffHostSE = null;
                        }
                    }
                    eventType = parser.next();
                }
            }
        } catch (Exception e) {
            Log.e(
                    TAG,
                    "readDynamicSettingsFromFile: Could not parse dynamic AIDs file, trashing",
                    e);
            settingsFile.delete();
        } finally {
            if (fis != null) {
                try {
                    fis.close();
                } catch (IOException e) {
                }
            }
        }
        return readSettingsMap;
    }

    private void readDynamicSettingsLocked() {
        Map<Integer, List<Pair<ComponentName, DynamicSettings>>> readSettingsMap =
                readDynamicSettingsFromFile(mDynamicSettingsFile);
        for (Integer userId : readSettingsMap.keySet()) {
            UserServices services = findOrCreateUserLocked(userId);
            List<Pair<ComponentName, DynamicSettings>> componentNameDynamicServiceStatusPairs =
                    readSettingsMap.get(userId);
            int pairsSize = componentNameDynamicServiceStatusPairs.size();
            for (int i = 0; i < pairsSize; i++) {
                Pair<ComponentName, DynamicSettings> pair =
                        componentNameDynamicServiceStatusPairs.get(i);
                services.dynamicSettings.put(pair.first, pair.second);
            }
        }
    }

    @VisibleForTesting
    static Map<Integer, List<Pair<ComponentName, OtherServiceStatus>>> readOtherFromFile(
            SettingsFile settingsFile) {
        Map<Integer, List<Pair<ComponentName, OtherServiceStatus>>> readSettingsMap =
                new HashMap<>();
        Log.d(TAG, "readOtherFromFile");

        InputStream fis = null;
        try {
            if (!settingsFile.exists()) {
                Log.d(TAG, "readOtherFromFile: Other settings file does not exist.");
                return new HashMap<>();
            }
            fis = settingsFile.openRead();
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(fis, null);
            int eventType = parser.getEventType();
            while (eventType != XmlPullParser.START_TAG
                    && eventType != XmlPullParser.END_DOCUMENT) {
                eventType = parser.next();
            }
            String tagName = parser.getName();
            if ("services".equals(tagName)) {
                boolean checked = false;
                ComponentName currentComponent = null;
                int currentUid = -1;

                while (eventType != XmlPullParser.END_DOCUMENT) {
                    tagName = parser.getName();
                    if (eventType == XmlPullParser.START_TAG) {
                        if ("service".equals(tagName) && parser.getDepth() == 2) {
                            String compString = parser.getAttributeValue(null, "component");
                            String uidString = parser.getAttributeValue(null, "uid");
                            String checkedString = parser.getAttributeValue(null, "checked");
                            if (compString == null || uidString == null || checkedString == null) {
                                Log.e(TAG, "readOtherFromFile: Invalid service attributes");
                            } else {
                                try {
                                    currentUid = Integer.parseInt(uidString);
                                    currentComponent =
                                            ComponentName.unflattenFromString(compString);
                                    checked = checkedString.equals("true") ? true : false;
                                } catch (NumberFormatException e) {
                                    Log.e(TAG, "readOtherFromFile: Could not parse service uid");
                                }
                            }
                        }
                    } else if (eventType == XmlPullParser.END_TAG) {
                        if ("service".equals(tagName)) {
                            // See if we have a valid service
                            if (currentComponent != null && currentUid >= 0) {
                                if (VDBG) {
                                    Log.d(TAG, "readOtherFromFile: end of service tag");
                                }
                                final int userId =
                                        UserHandle.getUserHandleForUid(currentUid).getIdentifier();
                                OtherServiceStatus status =
                                        new OtherServiceStatus(currentUid, checked);
                                if (VDBG) {
                                    Log.d(TAG, "readOtherFromFile: ## user id - " + userId);
                                }
                                if (!readSettingsMap.containsKey(userId)) {
                                    readSettingsMap.put(userId, new ArrayList<>());
                                }
                                readSettingsMap
                                        .get(userId)
                                        .add(new Pair<>(currentComponent, status));
                            }
                            currentUid = -1;
                            currentComponent = null;
                            checked = false;
                        }
                    }
                    eventType = parser.next();
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "readOtherFromFile: Could not parse others AIDs file, trashing", e);
            settingsFile.delete();
        } finally {
            if (fis != null) {
                try {
                    fis.close();
                } catch (IOException e) {
                    // It is safe to ignore I/O exceptions when closing FileInputStream
                }
            }
        }
        return readSettingsMap;
    }

    private void readOthersLocked() {
        if (DEBUG) {
            Log.d(TAG, "readOthersLocked");
        }
        Map<Integer, List<Pair<ComponentName, OtherServiceStatus>>> readSettingsMap =
                readOtherFromFile(mOthersFile);
        for (Integer userId : readSettingsMap.keySet()) {
            UserServices services = findOrCreateUserLocked(userId);
            List<Pair<ComponentName, OtherServiceStatus>> componentNameOtherServiceStatusPairs =
                    readSettingsMap.get(userId);
            int pairsSize = componentNameOtherServiceStatusPairs.size();
            for (int i = 0; i < pairsSize; i++) {
                Pair<ComponentName, OtherServiceStatus> pair =
                        componentNameOtherServiceStatusPairs.get(i);
                services.others.put(pair.first, pair.second);
            }
        }
    }

    private boolean writeDynamicSettingsLocked() {
        if (DEBUG) {
            Log.d(TAG, "writeDynamicSettingsLocked");
        }

        FileOutputStream fos = null;
        try {
            fos = mDynamicSettingsFile.startWrite();
            XmlSerializer out = Xml.newSerializer();
            out.setOutput(fos, "utf-8");
            out.startDocument(null, true);
            out.setFeature(XML_INDENT_OUTPUT_FEATURE, true);
            out.startTag(null, "services");
            for (int i = 0; i < mUserServices.size(); i++) {
                final UserServices user = mUserServices.valueAt(i);
                for (Map.Entry<ComponentName, DynamicSettings> service :
                        user.dynamicSettings.entrySet()) {
                    out.startTag(null, "service");
                    out.attribute(null, "component", service.getKey().flattenToString());
                    out.attribute(null, "uid", Integer.toString(service.getValue().uid));
                    if (service.getValue().offHostSE != null) {
                        out.attribute(null, "offHostSE", service.getValue().offHostSE);
                    }
                    if (service.getValue().shouldDefaultToObserveModeStr != null) {
                        out.attribute(
                                null,
                                "shouldDefaultToObserveMode",
                                service.getValue().shouldDefaultToObserveModeStr);
                    }
                    if (service.getValue().requireDeviceScreenOnStr != null) {
                        out.attribute(
                                null,
                                "requireDeviceScreenOn",
                                service.getValue().requireDeviceScreenOnStr);
                    }
                    if (service.getValue().requireDeviceUnlockStr != null) {
                        out.attribute(
                                null,
                                "requireDeviceUnlock",
                                service.getValue().requireDeviceUnlockStr);
                    }
                    for (AidGroup group : service.getValue().aidGroups.values()) {
                        group.writeAsXml(out);
                    }
                    out.startTag(null, "pl_filters");
                    for (Map.Entry<String, Boolean> filter :
                            service.getValue().pollingLoopFilters.entrySet()) {
                        out.startTag(null, "pl_filter");
                        out.attribute(null, "value", filter.getKey());
                        out.attribute(null, "auto_transact", Boolean.toString(filter.getValue()));
                        out.endTag(null, "pl_filter");
                    }
                    out.endTag(null, "pl_filters");
                    out.startTag(null, "pl_pattern_filters");
                    for (Map.Entry<String, Boolean> filter :
                            service.getValue().pollingLoopPatternFilters.entrySet()) {
                        out.startTag(null, "pl_pattern_filter");
                        out.attribute(null, "value", filter.getKey());
                        out.attribute(null, "auto_transact", Boolean.toString(filter.getValue()));
                        out.endTag(null, "pl_pattern_filter");
                    }
                    out.endTag(null, "pl_pattern_filters");
                    out.endTag(null, "service");
                }
            }
            out.endTag(null, "services");
            out.endDocument();
            mDynamicSettingsFile.finishWrite(fos);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "writeDynamicSettingsLocked: Error writing dynamic AIDs", e);
            if (fos != null) {
                mDynamicSettingsFile.failWrite(fos);
            }
            return false;
        }
    }

    private boolean writeOthersLocked() {
        if (VDBG) {
            Log.d(TAG, "writeOthersLocked");
        }

        FileOutputStream fos = null;
        try {
            fos = mOthersFile.startWrite();
            XmlSerializer out = new FastXmlSerializer();
            out.setOutput(fos, "utf-8");
            out.startDocument(null, true);
            out.setFeature(XML_INDENT_OUTPUT_FEATURE, true);
            out.startTag(null, "services");

            if (VDBG) {
                Log.d(TAG, "writeOthersLocked: userServices.size: " + mUserServices.size());
            }
            for (int i = 0; i < mUserServices.size(); i++) {
                final UserServices user = mUserServices.valueAt(i);
                int userId = mUserServices.keyAt(i);
                // Checking for 1 times
                if (VDBG) {
                    Log.d(TAG, "writeOthersLocked: userId: " + userId);
                    Log.d(TAG, "writeOthersLocked: others size: " + user.others.size());
                }
                ArrayList<ComponentName> currentService = new ArrayList<ComponentName>();
                for (Map.Entry<ComponentName, OtherServiceStatus> service :
                        user.others.entrySet()) {
                    if (VDBG) {
                        Log.d(
                                TAG,
                                "writeOthersLocked: component: "
                                        + service.getKey().flattenToString()
                                        + ", checked: "
                                        + service.getValue().checked);
                    }

                    boolean hasDupe = false;
                    for (ComponentName cn : currentService) {
                        if (cn.equals(service.getKey())) {
                            hasDupe = true;
                            break;
                        }
                    }
                    if (hasDupe) {
                        continue;
                    } else {
                        if (VDBG) {
                            Log.d(TAG, "writeOthersLocked: Already written");
                        }
                        currentService.add(service.getKey());
                    }

                    out.startTag(null, "service");
                    out.attribute(null, "component", service.getKey().flattenToString());
                    out.attribute(null, "uid", Integer.toString(service.getValue().uid));
                    out.attribute(null, "checked", Boolean.toString(service.getValue().checked));
                    out.endTag(null, "service");
                }
            }
            out.endTag(null, "services");
            out.endDocument();
            mOthersFile.finishWrite(fos);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "writeOthersLocked: Error writing other status", e);
            if (fos != null) {
                mOthersFile.failWrite(fos);
            }
            return false;
        }
    }

    public boolean setOffHostSecureElement(
            int userId, int uid, ComponentName componentName, String offHostSE) {
        if (DEBUG) {
            Log.d(
                    TAG,
                    "setOffHostSecureElement: componentName: "
                            + componentName.flattenToString()
                            + " offHostSE="
                            + offHostSE);
        }
        ArrayList<ApduServiceInfo> newServices = null;
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            // Check if we can find this service
            ApduServiceInfo serviceInfo = getService(userId, componentName);
            if (serviceInfo == null) {
                Log.e(TAG, "setOffHostSecureElement: Service " + componentName + " does not exist");
                return false;
            }
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                // This is probably a good indication something is wrong here.
                // Either newer service installed with different uid (but then
                // we should have known about it), or somebody calling us from
                // a different uid.
                Log.e(TAG, "setOffHostSecureElement: UID mismatch");
                return false;
            }
            if (offHostSE == null || serviceInfo.isOnHost()) {
                Log.e(TAG, "setOffHostSecureElement: OffHostSE mismatch with Service type");
                return false;
            }

            DynamicSettings dynSettings = services.dynamicSettings.get(componentName);
            if (dynSettings == null) {
                dynSettings = new DynamicSettings(serviceInfo.getUid());
            }
            dynSettings.offHostSE = offHostSE;
            boolean success = writeDynamicSettingsLocked();
            if (!success) {
                Log.e(TAG, "setOffHostSecureElement: Failed to persist AID group");
                dynSettings.offHostSE = null;
                return false;
            }

            serviceInfo.setOffHostSecureElement(offHostSE);
            newServices = new ArrayList<ApduServiceInfo>(services.services.values());
        }
        // Make callback without the lock held
        mCallback.onServicesUpdated(userId, newServices, true);
        return true;
    }

    public boolean resetOffHostSecureElement(int userId, int uid, ComponentName componentName) {
        ArrayList<ApduServiceInfo> newServices = null;
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            // Check if we can find this service
            ApduServiceInfo serviceInfo = getService(userId, componentName);
            if (serviceInfo == null) {
                Log.e(
                        TAG,
                        "resetOffHostSecureElement: Service " + componentName + " does not exist");
                return false;
            }
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                // This is probably a good indication something is wrong here.
                // Either newer service installed with different uid (but then
                // we should have known about it), or somebody calling us from
                // a different uid.
                Log.e(TAG, "resetOffHostSecureElement: UID mismatch");
                return false;
            }
            if (serviceInfo.isOnHost() || serviceInfo.getOffHostSecureElement() == null) {
                Log.e(TAG, "resetOffHostSecureElement: OffHostSE is not set");
                return false;
            }

            DynamicSettings dynSettings = services.dynamicSettings.get(componentName);
            String offHostSE = dynSettings.offHostSE;
            dynSettings.offHostSE = null;
            boolean success = writeDynamicSettingsLocked();
            if (!success) {
                Log.e(TAG, "resetOffHostSecureElement: Failed to persist AID group");
                dynSettings.offHostSE = offHostSE;
                return false;
            }

            serviceInfo.resetOffHostSecureElement();
            newServices = new ArrayList<ApduServiceInfo>(services.services.values());
        }
        // Make callback without the lock held
        mCallback.onServicesUpdated(userId, newServices, true);
        return true;
    }

    public boolean setShouldDefaultToObserveModeForService(
            int userId, int uid, ComponentName componentName, boolean enable) {
        if (DEBUG) {
            Log.d(
                    TAG,
                    "setShouldDefaultToObserveModeForService: componentName="
                            + componentName.flattenToString()
                            + " enable="
                            + enable);
        }
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            // Check if we can find this service
            ApduServiceInfo serviceInfo = getService(userId, componentName);
            if (serviceInfo == null) {
                Log.e(
                        TAG,
                        "setShouldDefaultToObserveModeForService: Service "
                                + componentName
                                + " does not exist");
                return false;
            }
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                // This is probably a good indication something is wrong here.
                // Either newer service installed with different uid (but then
                // we should have known about it), or somebody calling us from
                // a different uid.
                Log.e(TAG, "setShouldDefaultToObserveModeForService UID mismatch");
                return false;
            }
            serviceInfo.setShouldDefaultToObserveMode(enable);
            DynamicSettings dynSettings = services.dynamicSettings.get(componentName);
            if (dynSettings == null) {
                dynSettings = new DynamicSettings(serviceInfo.getUid());
                dynSettings.offHostSE = null;
                services.dynamicSettings.put(componentName, dynSettings);
            }
            dynSettings.shouldDefaultToObserveModeStr = Boolean.toString(enable);
        }
        return true;
    }

    public void setRequireDeviceScreenOnForService(
            int userId, int uid, ComponentName componentName, boolean enable) {
        if (DEBUG) {
            Log.d(
                    TAG,
                    "setRequireDeviceScreenOnForService: componentName="
                            + componentName.flattenToString()
                            + " enable="
                            + enable);
        }
        ArrayList<ApduServiceInfo> newServices = null;
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            ApduServiceInfo serviceInfo = services.services.get(componentName);
            if (serviceInfo == null) {
                throw new IllegalArgumentException(
                        "Service with component name " + componentName + " is not registered");
            }
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                Log.e(TAG, "setRequireDeviceScreenOnForService UID mismatch");
                throw new IllegalArgumentException(
                        "UID mismatch between caller and service " + componentName);
            }
            if (serviceInfo.requiresScreenOn() == enable) {
                return;
            }
            if (android.nfc.Flags.screenStateAttributeToggle()) {
                serviceInfo.setRequiresScreenOn(enable);
            } else {
                throw new IllegalStateException(
                        "setRequireDeviceScreenOnForService without "
                                + "android.nfc.Flags.FLAG_SCREEN_STATE_ATTRIBUTE_TOGGLE");
            }
            DynamicSettings settings = getOrCreateSettings(services, componentName, uid);
            settings.requireDeviceScreenOnStr = Boolean.toString(enable);
            newServices = new ArrayList<ApduServiceInfo>(services.services.values());
        }
        mCallback.onServicesUpdated(userId, newServices, true);
    }

    public void setRequireDeviceUnlockForService(
            int userId, int uid, ComponentName componentName, boolean enable) {
        if (DEBUG) {
            Log.d(
                    TAG,
                    "setRequireDeviceUnlockForService: componentName="
                            + componentName.flattenToString()
                            + " enable="
                            + enable);
        }
        ArrayList<ApduServiceInfo> newServices = null;
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            ApduServiceInfo serviceInfo = services.services.get(componentName);
            if (serviceInfo == null) {
                throw new IllegalArgumentException(
                        "Service with component name " + componentName + " is not registered");
            }
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                Log.e(TAG, "setRequireDeviceUnlockForService UID mismatch");
                throw new IllegalArgumentException(
                        "UID mismatch between caller and service " + componentName);
            }
            if (serviceInfo.requiresUnlock() == enable) {
                return;
            }
            if (android.nfc.Flags.screenStateAttributeToggle()) {
                serviceInfo.setRequiresUnlock(enable);
            } else {
                throw new IllegalStateException(
                        "setRequireDeviceUnlockForService without "
                                + "android.nfc.Flags.FLAG_SCREEN_STATE_ATTRIBUTE_TOGGLE");
            }
            DynamicSettings settings = getOrCreateSettings(services, componentName, uid);
            settings.requireDeviceUnlockStr = Boolean.toString(enable);
            newServices = new ArrayList<ApduServiceInfo>(services.services.values());
        }
        mCallback.onServicesUpdated(userId, newServices, true);
    }

    public boolean registerPollingLoopFilterForService(
            int userId,
            int uid,
            ComponentName componentName,
            String pollingLoopFilter,
            boolean autoTransact) {
        if (DEBUG) {
            Log.d(
                    TAG,
                    "registerPollingLoopFilterForService: componentName="
                            + componentName.flattenToString()
                            + ", pollingLoopFilter="
                            + pollingLoopFilter
                            + ", autoTransact="
                            + autoTransact);
        }
        ArrayList<ApduServiceInfo> newServices = null;
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            // Check if we can find this service
            ApduServiceInfo serviceInfo = getService(userId, componentName);
            if (serviceInfo == null) {
                Log.e(
                        TAG,
                        "registerPollingLoopFilterForService: Service "
                                + componentName
                                + " does not exist");
                return false;
            }
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                // This is probably a good indication something is wrong here.
                // Either newer service installed with different uid (but then
                // we should have known about it), or somebody calling us from
                // a different uid.
                Log.e(TAG, "registerPollingLoopFilterForService: UID mismatch");
                return false;
            }
            if (!serviceInfo.isOnHost() && !autoTransact) {
                return false;
            }
            DynamicSettings dynamicSettings =
                    getOrCreateSettings(services, componentName, serviceInfo.getUid());
            dynamicSettings.pollingLoopFilters.put(pollingLoopFilter, autoTransact);
            serviceInfo.addPollingLoopFilter(pollingLoopFilter, autoTransact);
            newServices = new ArrayList<ApduServiceInfo>(services.services.values());
        }
        mCallback.onServicesUpdated(userId, newServices, true);
        return true;
    }

    public boolean removePollingLoopFilterForService(
            int userId, int uid, ComponentName componentName, String pollingLoopFilter) {
        if (DEBUG) {
            Log.d(
                    TAG,
                    "removePollingLoopFilterForService: componentName="
                            + componentName.flattenToString()
                            + ", pollingLoopFilter="
                            + pollingLoopFilter);
        }
        ArrayList<ApduServiceInfo> newServices = null;
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            // Check if we can find this service
            ApduServiceInfo serviceInfo = getService(userId, componentName);
            if (serviceInfo == null) {
                Log.e(
                        TAG,
                        "removePollingLoopFilterForService: Service "
                                + componentName
                                + " does not exist");
                return false;
            }
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                // This is probably a good indication something is wrong here.
                // Either newer service installed with different uid (but then
                // we should have known about it), or somebody calling us from
                // a different uid.
                Log.e(TAG, "removePollingLoopFilterForService: UID mismatch");
                return false;
            }
            DynamicSettings dynamicSettings =
                    getOrCreateSettings(services, componentName, serviceInfo.getUid());
            dynamicSettings.pollingLoopFilters.remove(pollingLoopFilter);
            serviceInfo.removePollingLoopFilter(pollingLoopFilter);
            newServices = new ArrayList<ApduServiceInfo>(services.services.values());
        }
        mCallback.onServicesUpdated(userId, newServices, true);
        return true;
    }

    public Set<String> getPollingLoopFiltersForService(
            int userId, int uid, ComponentName componentName) {
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            // Check if we can find this service
            ApduServiceInfo serviceInfo = getService(userId, componentName);
            if (serviceInfo == null) {
                throw new IllegalArgumentException(
                        "getPollingLoopFiltersForService: Service "
                                + componentName
                                + " does not exist");
            }
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                // This is probably a good indication something is wrong here.
                // Either newer service installed with different uid (but then
                // we should have known about it), or somebody calling us from
                // a different uid.
                throw new SecurityException("getPollingLoopFiltersForService: UID mismatch");
            }
            DynamicSettings dynamicSettings =
                    getOrCreateSettings(services, componentName, serviceInfo.getUid());
            return dynamicSettings.pollingLoopFilters.keySet();
        }
    }

    public boolean registerPollingLoopPatternFilterForService(
            int userId,
            int uid,
            ComponentName componentName,
            String pollingLoopPatternFilter,
            boolean autoTransact) {
        if (DEBUG) {
            Log.d(
                    TAG,
                    "registerPollingLoopPatternFilterForService: componentName="
                            + componentName.flattenToString()
                            + ", pollingLoopPatternFilter="
                            + pollingLoopPatternFilter
                            + ", autoTransact="
                            + autoTransact);
        }
        ArrayList<ApduServiceInfo> newServices = null;
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            // Check if we can find this service
            ApduServiceInfo serviceInfo = getService(userId, componentName);
            if (serviceInfo == null) {
                Log.e(
                        TAG,
                        "removePollingLoopFilterForService: Service "
                                + componentName
                                + " does not exist");
                return false;
            }
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                // This is probably a good indication something is wrong here.
                // Either newer service installed with different uid (but then
                // we should have known about it), or somebody calling us from
                // a different uid.
                Log.e(TAG, "removePollingLoopFilterForService: UID mismatch");
                return false;
            }
            if (!serviceInfo.isOnHost() && !autoTransact) {
                return false;
            }
            DynamicSettings dynamicSettings =
                    getOrCreateSettings(services, componentName, serviceInfo.getUid());
            dynamicSettings.pollingLoopPatternFilters.put(pollingLoopPatternFilter, autoTransact);
            serviceInfo.addPollingLoopPatternFilter(pollingLoopPatternFilter, autoTransact);
            newServices = new ArrayList<ApduServiceInfo>(services.services.values());
        }
        mCallback.onServicesUpdated(userId, newServices, true);
        return true;
    }

    public boolean removePollingLoopPatternFilterForService(
            int userId, int uid, ComponentName componentName, String pollingLoopPatternFilter) {
        if (DEBUG) {
            Log.d(
                    TAG,
                    "removePollingLoopPatternFilterForService: componentName="
                            + componentName.flattenToString()
                            + ", pollingLoopPatternFilter="
                            + pollingLoopPatternFilter);
        }
        ArrayList<ApduServiceInfo> newServices = null;
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            // Check if we can find this service
            ApduServiceInfo serviceInfo = getService(userId, componentName);
            if (serviceInfo == null) {
                Log.e(
                        TAG,
                        "removePollingLoopPatternFilterForService: Service "
                                + componentName
                                + " does not exist");
                return false;
            }
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                // This is probably a good indication something is wrong here.
                // Either newer service installed with different uid (but then
                // we should have known about it), or somebody calling us from
                // a different uid.
                Log.e(TAG, "removePollingLoopPatternFilterForService: UID mismatch");
                return false;
            }
            DynamicSettings dynamicSettings =
                    getOrCreateSettings(services, componentName, serviceInfo.getUid());
            dynamicSettings.pollingLoopPatternFilters.remove(pollingLoopPatternFilter);
            serviceInfo.removePollingLoopPatternFilter(pollingLoopPatternFilter);
            newServices = new ArrayList<ApduServiceInfo>(services.services.values());
        }
        mCallback.onServicesUpdated(userId, newServices, true);
        return true;
    }

    public Set<String> getPollingLoopPatternFiltersForService(
            int userId, int uid, ComponentName componentName) {
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            // Check if we can find this service
            ApduServiceInfo serviceInfo = getService(userId, componentName);
            if (serviceInfo == null) {
                throw new IllegalArgumentException(
                        "getPollingLoopFiltersForService: Service "
                                + componentName
                                + " does not exist");
            }
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                // This is probably a good indication something is wrong here.
                // Either newer service installed with different uid (but then
                // we should have known about it), or somebody calling us from
                // a different uid.
                throw new SecurityException("getPollingLoopFiltersForService: UID mismatch");
            }
            DynamicSettings dynamicSettings =
                    getOrCreateSettings(services, componentName, serviceInfo.getUid());
            return dynamicSettings.pollingLoopPatternFilters.keySet();
        }
    }

    public boolean registerAidGroupForService(
            int userId, int uid, ComponentName componentName, AidGroup aidGroup) {
        if (DEBUG) {
            Log.d(
                    TAG,
                    "registerAidGroupForService: componentName=" + componentName.flattenToString());
        }

        ArrayList<ApduServiceInfo> newServices = null;
        boolean success;
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            // Check if we can find this service
            ApduServiceInfo serviceInfo = getService(userId, componentName);
            if (serviceInfo == null) {
                Log.e(
                        TAG,
                        "registerAidGroupForService: Service " + componentName + " does not exist");
                logDynamicAidUpdate(
                        uid,
                        aidGroup,
                        StatsdUtils.DYNAMIC_AID_ACTION_REGISTERED,
                        StatsdUtils.DYNAMIC_AID_STATUS_FAILURE_SERVICE_NOT_FOUND);
                return false;
            }
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                // This is probably a good indication something is wrong here.
                // Either newer service installed with different uid (but then
                // we should have known about it), or somebody calling us from
                // a different uid.
                Log.e(TAG, "registerAidGroupForService: UID mismatch");
                logDynamicAidUpdate(
                        uid,
                        aidGroup,
                        StatsdUtils.DYNAMIC_AID_ACTION_REGISTERED,
                        StatsdUtils.DYNAMIC_AID_STATUS_FAILURE_UID_MISMATCH);
                return false;
            }
            // Do another AID validation, since a caller could have thrown in a
            // modified AidGroup object with invalid AIDs over Binder.
            List<String> aids = aidGroup.getAids();
            for (String aid : aids) {
                if (!CardEmulation.isValidAid(aid)) {
                    Log.e(TAG, "registerAidGroupForService: AID " + aid + " is not a valid AID");
                    logDynamicAidUpdate(
                            uid,
                            aidGroup,
                            StatsdUtils.DYNAMIC_AID_ACTION_REGISTERED,
                            StatsdUtils.DYNAMIC_AID_STATUS_FAILURE_INVALID_AID);
                    return false;
                }
            }
            if (com.android.nfc.module.flags.Flags.nfcPaymentAidPermissions()
                    && containsPaymentAid(aids)) {
                if (mContext.getPackageManager()
                                .checkPermission(
                                        NfcPermissions.NFC_PAYMENT_AID_CE,
                                        componentName.getPackageName())
                        != PackageManager.PERMISSION_GRANTED) {
                    Log.e(
                            TAG,
                            "registerAidGroupForService: Package "
                                    + componentName.getPackageName()
                                    + " requires permission "
                                    + NfcPermissions.NFC_PAYMENT_AID_CE
                                    + " to register payment AIDs");
                    return false;
                }
            }
            serviceInfo.setDynamicAidGroup(aidGroup);
            DynamicSettings dynSettings = services.dynamicSettings.get(componentName);
            if (dynSettings == null) {
                dynSettings = new DynamicSettings(serviceInfo.getUid());
                dynSettings.offHostSE = null;
                services.dynamicSettings.put(componentName, dynSettings);
            }
            dynSettings.aidGroups.put(aidGroup.getCategory(), aidGroup);
            success = writeDynamicSettingsLocked();
            if (success) {
                newServices = new ArrayList<ApduServiceInfo>(services.services.values());
            } else {
                Log.e(TAG, "registerAidGroupForService: Failed to persist AID group");
                // Undo registration
                dynSettings.aidGroups.remove(aidGroup.getCategory());
            }
            logDynamicAidUpdate(
                    uid,
                    aidGroup,
                    StatsdUtils.DYNAMIC_AID_ACTION_REGISTERED,
                    success
                            ? StatsdUtils.DYNAMIC_AID_STATUS_SUCCESS
                            : StatsdUtils.DYNAMIC_AID_STATUS_FAILURE_PERSIST_FAILED);
        }
        if (success) {
            List<ApduServiceInfo> otherServices =
                    getServicesForCategory(userId, CardEmulation.CATEGORY_OTHER);
            invalidateOther(userId, otherServices);
            // Make callback without the lock held
            mCallback.onServicesUpdated(userId, newServices, true);
        }
        return success;
    }

    public int registerOtherForService(int userId, ComponentName componentName, boolean checked) {
        if (DEBUG) {
            Log.d(TAG, "registerOtherForService: checked:" + checked + ", " + componentName);
        }

        ArrayList<ApduServiceInfo> newServices = null;
        int success = SET_SERVICE_ENABLED_STATUS_FAILURE_UNKNOWN_ERROR;

        synchronized (mLock) {
            Log.d(TAG, "registerOtherForService: / ComponentName" + componentName);
            ApduServiceInfo serviceInfo = getService(userId, componentName);

            if (serviceInfo == null) {
                Log.e(TAG, "registerOtherForService: Service " + componentName + "does not exist");
                return SET_SERVICE_ENABLED_STATUS_FAILURE_INVALID_SERVICE;
            }

            success =
                    updateOtherServiceStatus(userId, serviceInfo, checked)
                            ? SET_SERVICE_ENABLED_STATUS_OK
                            : SET_SERVICE_ENABLED_STATUS_FAILURE_ALREADY_SET;

            if (success == SET_SERVICE_ENABLED_STATUS_OK) {
                UserServices userService = findOrCreateUserLocked(userId);
                newServices = new ArrayList<ApduServiceInfo>(userService.services.values());
            } else {
                Log.e(TAG, "registerOtherForService: Fail to other checked");
            }
        }

        if (success == SET_SERVICE_ENABLED_STATUS_OK) {
            if (DEBUG) {
                Log.d(
                        TAG,
                        "registerOtherForService: other list update due to User Select "
                                + componentName);
            }
            mCallback.onServicesUpdated(userId, Collections.unmodifiableList(newServices), false);
        }

        return success;
    }

    public AidGroup getAidGroupForService(
            int userId, int uid, ComponentName componentName, String category) {
        if (DEBUG) {
            Log.d(TAG, "getAidGroupForService: componentName=" + componentName.flattenToString());
        }

        ApduServiceInfo serviceInfo = getService(userId, componentName);
        if (serviceInfo != null) {
            if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                Log.e(TAG, "getAidGroupForService: UID mismatch");
                return null;
            }
            return serviceInfo.getDynamicAidGroupForCategory(category);
        } else {
            Log.e(TAG, "getAidGroupForService: Could not find service " + componentName);
            return null;
        }
    }

    public boolean removeAidGroupForService(
            int userId, int uid, ComponentName componentName, String category) {
        if (DEBUG) {
            Log.d(TAG, "removeAidGroupForService");
        }

        boolean success = false;
        ArrayList<ApduServiceInfo> newServices = null;
        synchronized (mLock) {
            UserServices services = findOrCreateUserLocked(userId);
            ApduServiceInfo serviceInfo = getService(userId, componentName);
            if (serviceInfo != null) {
                if (!NfcInjector.isPrivileged(uid) && serviceInfo.getUid() != uid) {
                    // Calling from different uid
                    Log.e(TAG, "removeAidGroupForService: UID mismatch");
                    logDynamicAidUpdate(
                            uid,
                            category,
                            new String[0],
                            StatsdUtils.DYNAMIC_AID_ACTION_REMOVED,
                            StatsdUtils.DYNAMIC_AID_STATUS_FAILURE_UID_MISMATCH);
                    return false;
                }
                if (!serviceInfo.removeDynamicAidGroupForCategory(category)) {
                    Log.e(
                            TAG,
                            "removeAidGroupForService: Could not find dynamic AIDs for category "
                                    + category);
                    logDynamicAidUpdate(
                            uid,
                            category,
                            new String[0],
                            StatsdUtils.DYNAMIC_AID_ACTION_REMOVED,
                            StatsdUtils.DYNAMIC_AID_STATUS_FAILURE_DYNAMIC_AID_GROUP_NOT_FOUND);
                    return false;
                }
                // Remove from local cache
                DynamicSettings dynSettings = services.dynamicSettings.get(componentName);
                if (dynSettings != null) {
                    AidGroup deletedGroup = dynSettings.aidGroups.remove(category);
                    success = writeDynamicSettingsLocked();
                    if (success) {
                        newServices = new ArrayList<ApduServiceInfo>(services.services.values());
                        logDynamicAidUpdate(
                                uid,
                                deletedGroup,
                                StatsdUtils.DYNAMIC_AID_ACTION_REMOVED,
                                StatsdUtils.DYNAMIC_AID_STATUS_SUCCESS);
                    } else {
                        Log.e(TAG, "removeAidGroupForService: Could not persist deleted AID group");
                        dynSettings.aidGroups.put(category, deletedGroup);
                        logDynamicAidUpdate(
                                uid,
                                category,
                                new String[0],
                                StatsdUtils.DYNAMIC_AID_ACTION_REMOVED,
                                StatsdUtils.DYNAMIC_AID_STATUS_FAILURE_PERSIST_FAILED);
                        return false;
                    }
                } else {
                    Log.e(
                            TAG,
                            "removeAidGroupForService: Could not find aid group in "
                                    + "local cache");
                    logDynamicAidUpdate(
                            uid,
                            category,
                            new String[0],
                            StatsdUtils.DYNAMIC_AID_ACTION_REMOVED,
                            StatsdUtils
                                    .DYNAMIC_AID_STATUS_FAILURE_AID_GROUP_NOT_FOUND_IN_LOCAL_CACHE);
                    return false;
                }
            } else {
                Log.e(
                        TAG,
                        "removeAidGroupForService: Service " + componentName + " does not exist");
                logDynamicAidUpdate(
                        uid,
                        category,
                        new String[0],
                        StatsdUtils.DYNAMIC_AID_ACTION_REMOVED,
                        StatsdUtils.DYNAMIC_AID_STATUS_FAILURE_SERVICE_NOT_FOUND);
            }
        }
        if (success) {
            List<ApduServiceInfo> otherServices =
                    getServicesForCategory(userId, CardEmulation.CATEGORY_OTHER);
            invalidateOther(userId, otherServices);
            mCallback.onServicesUpdated(userId, newServices, true);
        }
        return success;
    }

    private void logDynamicAidUpdate(int uid, AidGroup aidGroup, int action, int status) {
        String categoryStr = aidGroup != null ? aidGroup.getCategory() : null;
        List<String> aidList = aidGroup != null ? aidGroup.getAids() : Collections.emptyList();
        String[] aids = aidList.toArray(new String[0]);
        logDynamicAidUpdate(uid, categoryStr, aids, action, status);
    }

    private void logDynamicAidUpdate(
            int uid, String categoryStr, String[] aids, int action, int status) {
        int category = getAidCategoryEnum(categoryStr);
        int[] aidFilterTypes = getAidFilterTypes(aids);

        NfcStatsLog.write(
                NfcStatsLog.NFC_DYNAMIC_AID_UPDATE_OCCURRED,
                uid,
                category,
                aids,
                aidFilterTypes,
                action,
                status);
    }

    private int getAidCategoryEnum(String category) {
        if (CardEmulation.CATEGORY_PAYMENT.equals(category)) {
            return StatsdUtils.AID_CATEGORY_PAYMENT;
        } else if (CardEmulation.CATEGORY_OTHER.equals(category)) {
            return StatsdUtils.AID_CATEGORY_OTHER;
        }
        return StatsdUtils.AID_CATEGORY_UNKNOWN;
    }

    private int[] getAidFilterTypes(String[] aids) {
        if (aids == null) return new int[0];
        int[] filterTypes = new int[aids.length];
        for (int i = 0; i < aids.length; i++) {
            String aid = aids[i];
            if (aid != null && aid.endsWith("*")) {
                filterTypes[i] = StatsdUtils.AID_FILTER_TYPE_PREFIX;
            } else if (aid != null && aid.endsWith("#")) {
                filterTypes[i] = StatsdUtils.AID_FILTER_TYPE_SUBSET;
            } else {
                filterTypes[i] = StatsdUtils.AID_FILTER_TYPE_EXACT;
            }
        }
        return filterTypes;
    }

    boolean doesServiceShouldDefaultToObserveMode(int userId, ComponentName service) {
        if (service == null) {
            return false;
        }
        UserServices services = findOrCreateUserLocked(userId);
        ApduServiceInfo serviceInfo = services.services.get(service);
        if (serviceInfo == null) {
            Log.d(TAG, "doesServiceShouldDefaultToObserveMode: serviceInfo is null");
            return true;
        }
        return serviceInfo.shouldDefaultToObserveMode();
    }

    private boolean updateOtherServiceStatus(int userId, ApduServiceInfo service, boolean checked) {
        UserServices userServices = findOrCreateUserLocked(userId);

        OtherServiceStatus status = userServices.others.get(service.getComponent());
        // This is Error handling code if otherServiceStatus is null
        if (status == null) {
            Log.d(TAG, "updateOtherServiceStatus: " + service.getComponent() + " status is null");
            return false;
        }

        if (service.isCategoryOtherServiceEnabled() == checked) {
            Log.d(TAG, "updateOtherServiceStatus: already same status: " + checked);
            return false;
        }

        service.setCategoryOtherServiceEnabled(checked);
        status.checked = checked;

        return writeOthersLocked();
    }

    private DynamicSettings getOrCreateSettings(
            UserServices services, ComponentName componentName, int uid) {
        if (!services.dynamicSettings.containsKey(componentName)) {
            services.dynamicSettings.put(componentName, new DynamicSettings(uid));
        }
        return services.dynamicSettings.get(componentName);
    }

    public void dump(FileDescriptor fd, PrintWriter pw, String[] args) {
        pw.println("Registered HCE services for current user: ");
        ParcelFileDescriptor pFd;
        try {
            pFd = ParcelFileDescriptor.dup(fd);
            synchronized (mLock) {
                for (UserHandle uh : mUserHandles) {
                    Context userContext;
                    try {
                        userContext = mContext.createContextAsUser(uh, /* flags= */ 0);
                    } catch (IllegalStateException e) {
                        Log.e(TAG, "dump: Could not create user context", e);
                        continue;
                    }
                    UserManager um = userContext.getSystemService(UserManager.class);
                    String userName = (um != null) ? um.getUserName() : "unknown";
                    pw.println("User " + Utils.maskSubstring(userName, 3));
                    UserServices userServices = findOrCreateUserLocked(uh.getIdentifier());
                    for (ApduServiceInfo service : userServices.services.values()) {
                        service.dump(pFd, pw, args);
                        pw.println("");
                    }
                    pw.println("");
                }
            }
            pFd.close();
        } catch (IOException e) {
            pw.println("Failed to dump HCE services: " + e);
        }
    }

    /**
     * Dump debugging information as a RegisteredServicesCacheProto
     *
     * <p>Note: See proto definition in frameworks/base/core/proto/android/nfc/card_emulation.proto
     * When writing a nested message, must call {@link ProtoOutputStream#start(long)} before and
     * {@link ProtoOutputStream#end(long)} after. Never reuse a proto field number. When removing a
     * field, mark it as reserved.
     */
    void dumpDebug(ProtoOutputStream proto) {
        UserServices userServices = findOrCreateUserLocked(ActivityManager.getCurrentUser());
        for (ApduServiceInfo service : userServices.services.values()) {
            long token = proto.start(RegisteredServicesCacheProto.APDU_SERVICE_INFOS);
            service.dumpDebug(proto);
            proto.end(token);
        }
    }

    private boolean isSameServices(List<ApduServiceInfo> oldList, List<ApduServiceInfo> newList) {
        if (oldList == null || newList == null) return false;
        if (oldList.size() != newList.size()) return false;

        for (ApduServiceInfo newService : newList) {
            ApduServiceInfo oldService =
                    findService(oldList, newService.getComponent(), newService.getUid());
            if (oldService == null) {
                return false;
            }
            if (!isServiceConfigEqual(oldService, newService)) {
                return false;
            }
        }
        return true;
    }

    private ApduServiceInfo findService(
            List<ApduServiceInfo> list, ComponentName component, int uid) {
        for (ApduServiceInfo service : list) {
            if (service.getComponent().equals(component) && service.getUid() == uid) {
                return service;
            }
        }
        return null;
    }

    private boolean isServiceConfigEqual(ApduServiceInfo s1, ApduServiceInfo s2) {
        if (s1 == s2) return true;
        if (s1 == null || s2 == null) return false;

        if (s1.isOnHost() != s2.isOnHost()) return false;
        if (!Objects.equals(s1.getDescription(), s2.getDescription())) return false;
        if (!Objects.equals(s1.getOffHostSecureElement(), s2.getOffHostSecureElement())) {
            return false;
        }
        if (!isAidGroupsEqual(s1.getAidGroups(), s2.getAidGroups())) return false;
        if (s1.shouldDefaultToObserveMode() != s2.shouldDefaultToObserveMode()) return false;
        if (s1.requiresScreenOn() != s2.requiresScreenOn()) return false;
        if (s1.requiresUnlock() != s2.requiresUnlock()) return false;
        if (!Objects.equals(s1.getPollingLoopFilters(), s2.getPollingLoopFilters())) return false;
        if (!isPatternListEqual(
                s1.getPollingLoopPatternFilters(), s2.getPollingLoopPatternFilters())) {
            return false;
        }

        return true;
    }

    private static boolean isAidGroupsEqual(List<AidGroup> l1, List<AidGroup> l2) {
        if (l1 == l2) return true;
        if (l1 == null || l2 == null) return false;
        if (l1.size() != l2.size()) return false;

        for (AidGroup g1 : l1) {
            AidGroup g2 = findAidGroupByCategory(l2, g1.getCategory());
            if (g2 == null) return false;
            if (!Objects.equals(g1.getAids(), g2.getAids())) return false;
        }
        return true;
    }

    private static AidGroup findAidGroupByCategory(List<AidGroup> list, String category) {
        for (AidGroup group : list) {
            if (Objects.equals(group.getCategory(), category)) {
                return group;
            }
        }
        return null;
    }

    private static boolean isPatternListEqual(List<Pattern> l1, List<Pattern> l2) {
        if (l1 == l2) return true;
        if (l1 == null || l2 == null) return false;
        if (l1.size() != l2.size()) return false;

        for (int i = 0; i < l1.size(); i++) {
            if (!Objects.equals(l1.get(i).pattern(), l2.get(i).pattern())) {
                return false;
            }
            if (l1.get(i).flags() != l2.get(i).flags()) {
                return false;
            }
        }
        return true;
    }
}

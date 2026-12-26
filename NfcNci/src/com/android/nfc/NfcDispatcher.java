/*
 * Copyright (C) 2011 The Android Open Source Project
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

package com.android.nfc;

import static android.content.pm.PackageManager.MATCH_CLONE_PROFILE;
import static android.content.pm.PackageManager.MATCH_DEFAULT_ONLY;
import static android.nfc.Flags.enableNfcMainline;

import static com.android.nfc.NfcService.WAIT_FOR_OEM_CALLBACK_TIMEOUT_MS;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.app.PendingIntent.CanceledException;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProtoEnums;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.NameNotFoundException;
import android.content.pm.PackageManager.ResolveInfoFlags;
import android.content.pm.ResolveInfo;
import android.content.pm.verify.domain.DomainVerificationManager;
import android.content.pm.verify.domain.DomainVerificationUserState;
import android.content.res.Resources.NotFoundException;
import android.net.Uri;
import android.nfc.INfcOemExtensionCallback;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.Ndef;
import android.nfc.tech.NfcBarcode;
import android.nfc.tech.TagTechnology;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;
import android.os.ResultReceiver;
import android.os.UserHandle;
import android.os.UserManager;
import android.sysprop.NfcProperties;
import android.text.TextUtils;
import android.util.Log;
import android.util.proto.ProtoOutputStream;

import androidx.annotation.VisibleForTesting;

import com.android.nfc.RegisteredComponentCache.ComponentInfo;
import com.android.nfc.handover.HandoverDataParser;
import com.android.nfc.handover.PeripheralHandoverService;

import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/** Dispatch of NFC events to start activities */
class NfcDispatcher {
    private static final boolean DBG = NfcProperties.debug_enabled().orElse(true);
    private static final String TAG = "NfcDispatcher";

    static final int DISPATCH_SUCCESS = 1;
    static final int DISPATCH_FAIL = 2;
    static final int DISPATCH_UNLOCK = 3;
    static final int DISPATCH_SUCCESS_OEM = 4;

    private final Context mContext;
    private final RegisteredComponentCache mTechListFilters;
    private final ContentResolver mContentResolver;
    private final HandoverDataParser mHandoverDataParser;
    private final String[] mProvisioningMimes;
    private final ScreenStateHelper mScreenStateHelper;
    private final NfcUnlockManager mNfcUnlockManager;
    private final boolean mDeviceSupportsBluetooth;
    private final NfcInjector mNfcInjector;
    private final Handler mMessageHandler = new MessageHandler();
    private final Messenger mMessenger = new Messenger(mMessageHandler);
    private final AtomicBoolean mBluetoothEnabledByNfc;
    private final DeviceConfigFacade mDeviceConfigFacade;

    // Locked on this
    private PendingIntent mOverrideIntent;
    private IntentFilter[] mOverrideFilters;
    private String[][] mOverrideTechLists;
    private int mForegroundUid;
    private ForegroundUtils mForegroundUtils;
    private boolean mProvisioningOnly;
    private boolean mIsRetailDemoModeEnabled;
    private NfcAdapter mNfcAdapter;
    private boolean mIsTagAppPrefSupported;

    INfcOemExtensionCallback mNfcOemExtensionCallback;

    NfcDispatcher(
            Context context,
            HandoverDataParser handoverDataParser,
            NfcInjector nfcInjector,
            boolean provisionOnly,
            DeviceConfigFacade deviceConfigFacade) {
        mContext = context;
        mTechListFilters =
                new RegisteredComponentCache(
                        mContext,
                        NfcAdapter.ACTION_TECH_DISCOVERED,
                        NfcAdapter.ACTION_TECH_DISCOVERED,
                        nfcInjector);
        mContentResolver = context.getContentResolver();
        mHandoverDataParser = handoverDataParser;
        mNfcInjector = nfcInjector;
        mScreenStateHelper = new ScreenStateHelper(context);
        mNfcUnlockManager = NfcUnlockManager.getInstance();
        BluetoothManager bluetoothManager = mContext.getSystemService(BluetoothManager.class);
        mDeviceSupportsBluetooth =
                (bluetoothManager != null && bluetoothManager.getAdapter() != null);
        mForegroundUid = Process.INVALID_UID;
        mForegroundUtils =
                ForegroundUtils.getInstance(context.getSystemService(ActivityManager.class));
        mDeviceConfigFacade = deviceConfigFacade;
        synchronized (this) {
            mProvisioningOnly = provisionOnly;
        }
        mBluetoothEnabledByNfc = mNfcInjector.createAtomicBoolean();
        String[] provisionMimes = null;
        if (provisionOnly) {
            try {
                // Get accepted mime-types
                provisionMimes =
                        context.getResources().getStringArray(R.array.provisioning_mime_types);
            } catch (NotFoundException e) {
                provisionMimes = null;
            }
        }
        mProvisioningMimes = provisionMimes;
        mIsTagAppPrefSupported =
                mContext.getResources().getBoolean(R.bool.tag_intent_app_pref_supported);

        IntentFilter filter = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        mContext.registerReceiver(mBluetoothStatusReceiver, filter, Context.RECEIVER_EXPORTED);
    }

    void setOemExtension(INfcOemExtensionCallback nfcOemExtensionCallback) {
        mNfcOemExtensionCallback = nfcOemExtensionCallback;
    }

    @Override
    protected void finalize() throws Throwable {
        mContext.unregisterReceiver(mBluetoothStatusReceiver);
        super.finalize();
    }

    public synchronized void resetForegroundDispatch() {
        setForegroundDispatch(null, null, new String[][] {});
    }

    public synchronized void setForegroundDispatch(
            PendingIntent intent, IntentFilter[] filters, String[][] techLists) {
        if (DBG) {
            Log.d(
                    TAG,
                    "setForegroundDispatch: Uid "
                            + Binder.getCallingUid()
                            + (intent == null
                                    ? " Reset Foreground Dispatch"
                                    : " Set Foreground Dispatch"));
        }
        mOverrideIntent = intent;
        mOverrideFilters = filters;
        mOverrideTechLists = techLists;

        if (mOverrideIntent != null) {
            int callingUid = Binder.getCallingUid();
            if (mForegroundUid != callingUid) {
                mForegroundUtils.registerUidToBackgroundCallback(mForegroundCallback, callingUid);
                mForegroundUid = callingUid;
            }
        }
    }

    final ForegroundUtils.Callback mForegroundCallback = new ForegroundCallbackImpl();

    class ForegroundCallbackImpl implements ForegroundUtils.Callback {
        @Override
        public void onUidToBackground(int uid) {
            synchronized (NfcDispatcher.this) {
                if (mForegroundUid == uid) {
                    if (DBG) Log.d(TAG, "onUidToBackground: Uid " + uid + " switch to background.");
                    mForegroundUid = Process.INVALID_UID;
                    setForegroundDispatch(null, null, null);
                }
            }
        }
    }

    /** Sets whether the dispatcher is in provisioning-only mode. */
    public synchronized void setProvisioningMode(boolean provisioningOnly) {
        mProvisioningOnly = provisioningOnly;
    }

    /** Sets whether retail demo mode is enabled. */
    public synchronized void setRetailDemoModeEnabled(boolean enabled) {
        mIsRetailDemoModeEnabled = enabled;
    }

    private static Intent createNfcResolverIntent(
            Intent target, CharSequence title, List<ResolveInfo> resolutionList) {
        Intent resolverIntent = new Intent(NfcAdapter.ACTION_SHOW_NFC_RESOLVER);
        resolverIntent.putExtra(Intent.EXTRA_INTENT, target);
        resolverIntent.putExtra(Intent.EXTRA_TITLE, title);
        resolverIntent.putParcelableArrayListExtra(
                NfcAdapter.EXTRA_RESOLVE_INFOS, new ArrayList<>(resolutionList));
        resolverIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return resolverIntent;
    }

    private static List<ResolveInfo> queryNfcIntentActivitiesAsUser(
            PackageManager packageManager, Intent intent, UserHandle uh) {
        return packageManager.queryIntentActivitiesAsUser(
                intent, ResolveInfoFlags.of(MATCH_DEFAULT_ONLY | MATCH_CLONE_PROFILE), uh);
    }

    /** Shows the notifications to the user that has the apps, their names are private to it. */
    private static void showTagAppNotifications(
            Context context,
            NfcInjector injector,
            UserHandle user,
            List<String> allowAppNames,
            List<String> muteAppNames) {
        if (allowAppNames.isEmpty() && muteAppNames.isEmpty()) return;

        Context userContext = context.createContextAsUser(user, /* flags= */ 0);
        if (!allowAppNames.isEmpty()) {
            injector.createNfcTagAllowNotification(userContext, allowAppNames, true)
                    .startNotification();
        }
        if (!muteAppNames.isEmpty()) {
            injector.createNfcTagAllowNotification(userContext, muteAppNames, false)
                    .startNotification();
        }
    }

    private static boolean isMatchAdditionalActivityFilters(ResolveInfo info) {
        // check sdk version and contains permission
        if (info.activityInfo.applicationInfo.targetSdkVersion <= Build.VERSION_CODES.BAKLAVA) {
            return true;
        } else {
            // Additional check:
            // 1. The application is not stopped
            // 2. The activity must be protected by permission DISPATCH_NFC_MESSAGE
            if ((info.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_STOPPED) != 0) {
                Log.w(TAG, "Activity " + info.activityInfo.name + " stopped");
                return false;
            }
            boolean hasPermission =
                    TextUtils.equals(
                            info.activityInfo.permission,
                            "android.permission.DISPATCH_NFC_MESSAGE");
            if (!hasPermission) {
                Log.w(
                        TAG,
                        "Activity "
                                + info.activityInfo.name
                                + " does not have DISPATCH_NFC_MESSAGE permission");
            }
            return hasPermission;
        }
    }

    /** Helper for re-used objects and methods during a single tag dispatch. */
    static class DispatchInfo {
        public final Intent intent;
        public final Tag tag;

        Intent rootIntent;
        final Uri ndefUri;
        final String ndefMimeType;
        final PackageManager packageManager;
        final Context context;
        final NfcAdapter mNfcAdapter;
        final NfcInjector mInjector;
        final boolean mIsTagAppPrefSupported;
        final INfcOemExtensionCallback mNfcOemExtensionCallback;

        DispatchInfo(Context context, NfcInjector nfcInjector, Tag tag, NdefMessage message) {
            this(context, nfcInjector, tag, message, null);
        }

        DispatchInfo(
                Context context,
                NfcInjector nfcInjector,
                Tag tag,
                NdefMessage message,
                INfcOemExtensionCallback oemCallback) {
            mNfcOemExtensionCallback = oemCallback;
            intent = new Intent();
            intent.putExtra(NfcAdapter.EXTRA_TAG, tag);
            intent.putExtra(NfcAdapter.EXTRA_ID, tag.getId());
            if (message != null) {
                intent.putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, new NdefMessage[] {message});
                ndefUri = message.getRecords()[0].toUri();
                ndefMimeType = message.getRecords()[0].toMimeType();
            } else {
                ndefUri = null;
                ndefMimeType = null;
            }
            this.tag = tag;

            rootIntent = new Intent(context, NfcRootActivity.class);
            rootIntent.putExtra(NfcRootActivity.EXTRA_LAUNCH_INTENT, intent);
            rootIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);

            this.context = context;
            mInjector = nfcInjector;
            packageManager = context.getPackageManager();
            mIsTagAppPrefSupported =
                    context.getResources().getBoolean(R.bool.tag_intent_app_pref_supported);
            if (mIsTagAppPrefSupported) {
                mNfcAdapter = NfcAdapter.getDefaultAdapter(context.getApplicationContext());
            } else {
                mNfcAdapter = null;
            }
        }

        public Intent setNdefIntent() {
            intent.setAction(NfcAdapter.ACTION_NDEF_DISCOVERED);
            removeViewCategories();
            if (ndefUri != null) {
                intent.setData(ndefUri);
                return intent;
            } else if (ndefMimeType != null) {
                intent.setType(ndefMimeType);
                return intent;
            }
            return null;
        }

        public Intent setViewIntent() {
            intent.setAction(Intent.ACTION_VIEW);
            intent.addCategory(Intent.CATEGORY_DEFAULT);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            if (ndefUri != null) {
                intent.setData(ndefUri);
                return intent;
            } else if (ndefMimeType != null) {
                intent.setType(ndefMimeType);
                return intent;
            }
            return null;
        }

        /** Removes the categories added by setViewIntent(). */
        private void removeViewCategories() {
            intent.removeCategory(Intent.CATEGORY_DEFAULT);
            intent.removeCategory(Intent.CATEGORY_BROWSABLE);
        }

        public Intent setTechIntent() {
            intent.setData(null);
            intent.setType(null);
            intent.setAction(NfcAdapter.ACTION_TECH_DISCOVERED);
            removeViewCategories();
            return intent;
        }

        public Intent setTagIntent() {
            intent.setData(null);
            intent.setType(null);
            intent.setAction(NfcAdapter.ACTION_TAG_DISCOVERED);
            removeViewCategories();
            return intent;
        }

        public boolean hasIntentReceiver() {
            boolean status = false;
            List<UserHandle> luh = getCurrentActiveUserHandles();
            for (UserHandle uh : luh) {
                List<ResolveInfo> activities =
                        queryNfcIntentActivitiesAsUser(packageManager, intent, uh);
                activities =
                        activities.stream()
                                .filter(activity -> activity.activityInfo.exported)
                                .collect(Collectors.toList());
                if (activities.size() > 0) {
                    status = true;
                }
            }
            return status;
        }

        /**
         * Returns the user that has an activity for the intent, in the same order of preference as
         * in tryStartActivity(). It's the current user if there's no such activity. Apps that are
         * turned off in "Launch via NFC" aren't skipped, the user confirms the launch.
         */
        UserHandle getIntentReceiverUser(UserHandle currentUser) {
            if (hasIntentReceiver(currentUser)) return currentUser;
            for (UserHandle uh : getActiveUserHandles(currentUser)) {
                if (hasIntentReceiver(uh)) return uh;
            }
            return currentUser;
        }

        private boolean hasIntentReceiver(UserHandle user) {
            return queryNfcIntentActivitiesAsUser(packageManager, intent, user).stream()
                    .anyMatch(activity -> activity.activityInfo.exported);
        }

        public boolean isWebIntent() {
            return ndefUri != null
                    && ndefUri.normalizeScheme().getScheme() != null
                    && ndefUri.normalizeScheme().getScheme().startsWith("http");
        }

        /** Returns whether tryStartActivity() would open the link in an app verified for it. */
        public boolean isVerifiedAppLink() {
            if (ndefUri == null) {
                return false;
            }
            String host = ndefUri.getHost();
            if (TextUtils.isEmpty(host)) {
                return false;
            }

            UserHandle currentUser = UserHandle.of(ActivityManager.getCurrentUser());
            List<UserHandle> userHandles = new ArrayList<>(getActiveUserHandles(currentUser));
            userHandles.remove(currentUser);
            userHandles.add(0, currentUser);
            for (UserHandle uh : userHandles) {
                List<ResolveInfo> activities =
                        queryNfcIntentActivitiesAsUser(packageManager, intent, uh).stream()
                                .filter(ri -> ri.activityInfo != null && ri.activityInfo.exported)
                                .filter(
                                        ri ->
                                                !isMutedApp(
                                                        ri.activityInfo.packageName,
                                                        uh.getIdentifier()))
                                .toList();
                if (activities.isEmpty()) {
                    continue;
                }
                // The link would be opened in this user, other users don't matter.
                DomainVerificationManager dvm =
                        context.createContextAsUser(uh, /* flags= */ 0)
                                .getSystemService(DomainVerificationManager.class);
                if (dvm == null) {
                    return false;
                }
                for (ResolveInfo ri : activities) {
                    if (ri.handleAllWebDataURI) {
                        continue;
                    }

                    String packageName = ri.activityInfo.packageName;
                    try {
                        DomainVerificationUserState userState =
                                dvm.getDomainVerificationUserState(packageName);
                        if (userState != null && userState.isLinkHandlingAllowed()) {
                            if (isHostVerified(userState.getHostToStateMap(), host)) {
                                return true;
                            }
                        }
                    } catch (PackageManager.NameNotFoundException e) {
                        if (DBG) {
                            Log.w(
                                    TAG,
                                    "Package not found for domain verification: " + packageName,
                                    e);
                        }
                    }
                }
                return false;
            }
            return false;
        }

        private static boolean isHostVerified(Map<String, Integer> hostToStateMap, String host) {
            if (hostToStateMap == null || host == null) {
                return false;
            }
            Integer state = hostToStateMap.get(host);
            if (state != null
                    && (state == DomainVerificationUserState.DOMAIN_STATE_VERIFIED
                            || state == DomainVerificationUserState.DOMAIN_STATE_SELECTED)) {
                return true;
            }
            for (Map.Entry<String, Integer> entry : hostToStateMap.entrySet()) {
                String domain = entry.getKey();
                if (domain.startsWith("*.")) {
                    String rootDomain = domain.substring(2);
                    if (host.equalsIgnoreCase(rootDomain)
                            || host.toLowerCase(Locale.ROOT)
                                    .endsWith("." + rootDomain.toLowerCase(Locale.ROOT))) {
                        if (entry.getValue() == DomainVerificationUserState.DOMAIN_STATE_VERIFIED
                                || entry.getValue()
                                        == DomainVerificationUserState.DOMAIN_STATE_SELECTED) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        public String getUri() {
            return ndefUri.toString();
        }

        /** Returns whether the user has turned off "Launch via NFC" for the app. */
        private boolean isMutedApp(String packageName, int userId) {
            return mIsTagAppPrefSupported
                    && !mNfcAdapter
                            .getTagIntentAppPreferenceForUser(userId)
                            .getOrDefault(packageName, true);
        }

        /** Returns whether "Launch via NFC" is turned off in all active users that have the app. */
        boolean isMutedApp(String packageName) {
            boolean isMuted = false;
            for (UserHandle uh : getCurrentActiveUserHandles()) {
                // The list can contain apps that were uninstalled while the user wasn't active.
                if (!isInstalled(context.createContextAsUser(uh, /* flags= */ 0), packageName)) {
                    continue;
                }
                if (!isMutedApp(packageName, uh.getIdentifier())) return false;
                isMuted = true;
            }
            return isMuted;
        }

        private static boolean isInstalled(Context userContext, String packageName) {
            try {
                userContext.getPackageManager().getApplicationInfo(packageName, /* flags= */ 0);
                return true;
            } catch (NameNotFoundException e) {
                return false;
            }
        }

        List<ResolveInfo> checkPrefList(List<ResolveInfo> activities, int userId) {
            if (!mIsTagAppPrefSupported) return activities;
            ArrayList<ResolveInfo> filtered = new ArrayList<>(activities);

            // Collect AppNames to notify user about App launch for the first time
            List<String> allowAppNames = new ArrayList<>();
            List<String> muteAppNames = new ArrayList<>();

            int muteAppCount = 0;
            for (ResolveInfo resolveInfo : activities) {
                ActivityInfo activityInfo = resolveInfo.activityInfo;
                String pkgName = activityInfo.packageName;
                String appName =
                        context.getPackageManager()
                                .getApplicationLabel(activityInfo.applicationInfo)
                                .toString();
                Map<String, Boolean> preflist =
                        mNfcAdapter.getTagIntentAppPreferenceForUser(userId);
                if (DBG) {
                    Log.i(
                            TAG,
                            "checkPrefList: Intent: "
                                    + intent.toString()
                                    + ", activityInfo: "
                                    + activityInfo);
                }
                if (preflist.containsKey(pkgName)) {
                    if (!preflist.get(pkgName)) {
                        if (DBG) Log.d(TAG, "checkPrefList: mute:" + pkgName);
                        muteAppCount++;
                        filtered.remove(resolveInfo);
                        logMuteApp(activityInfo.applicationInfo.uid);
                    } else {
                        if (DBG) Log.d(TAG, "checkPrefList: allow:" + pkgName);
                    }
                } else {
                    boolean muteByDefault =
                            (intent.getAction() != NfcAdapter.ACTION_NDEF_DISCOVERED
                                            && intent.getAction() != Intent.ACTION_VIEW)
                                    && activityInfo.applicationInfo.targetSdkVersion
                                            > Build.VERSION_CODES.BAKLAVA;
                    if (muteByDefault) {
                        if (DBG) Log.d(TAG, "checkPrefList: mute:" + pkgName);
                        muteAppCount++;
                        filtered.remove(resolveInfo);
                        mNfcAdapter.setTagIntentAppPreferenceForUser(userId, pkgName, false);
                        logMuteApp(activityInfo.applicationInfo.uid);
                        muteAppNames.add(appName);
                    } else {
                        if (DBG) Log.d(TAG, "checkPrefList: allow:" + pkgName);
                        mNfcAdapter.setTagIntentAppPreferenceForUser(userId, pkgName, true);
                        allowAppNames.add(appName);
                    }
                }
            }
            if (muteAppCount > 0) {
                if (DBG) Log.d(TAG, "checkPrefList: muteAppCount = " + muteAppCount);
                if (filtered.size() > 0) {
                    if (enableNfcMainline()) {
                        rootIntent = createNfcResolverIntent(intent, null, filtered);
                    } else {
                        rootIntent.setClass(context, TechListChooserActivity.class);
                        rootIntent.putExtra(Intent.EXTRA_INTENT, intent);
                        rootIntent.putParcelableArrayListExtra(
                                TechListChooserActivity.EXTRA_RESOLVE_INFOS, filtered);
                    }
                }
            }
            showTagAppNotifications(
                    context, mInjector, UserHandle.of(userId), allowAppNames, muteAppNames);
            return filtered;
        }

        /**
         * Launch the activity via a (single) NFC root task, so that it creates a new task stack
         * instead of interfering with any existing task stack for that activity. NfcRootActivity
         * acts as the task root, it immediately calls start activity on the intent it is passed.
         */
        boolean tryStartActivity() {
            return tryStartActivityInternal(false);
        }

        /** Same as tryStartActivity(), but do more check before start */
        boolean tryStartActivitySafer() {
            return tryStartActivityInternal(true);
        }

        boolean tryStartActivityInternal(boolean checkEligible) {
            // Ideally we'd have used startActivityForResult() to determine whether the
            // NfcRootActivity was able to launch the intent, but startActivityForResult()
            // is not available on Context. Instead, we query the PackageManager beforehand
            // to determine if there is an Activity to handle this intent, and base the
            // result of off that.
            // try current user if there is an Activity to handle this intent
            List<ResolveInfo> activities =
                    queryNfcIntentActivitiesAsUser(
                            packageManager,
                            intent,
                            UserHandle.of(ActivityManager.getCurrentUser()));
            activities =
                    activities.stream()
                            .filter(
                                    activity -> {
                                        if (checkEligible) {
                                            return activity.activityInfo.exported
                                                    && isMatchAdditionalActivityFilters(activity);
                                        } else {
                                            return activity.activityInfo.exported;
                                        }
                                    })
                            .collect(Collectors.toList());
            if (mIsTagAppPrefSupported) {
                activities = checkPrefList(activities, ActivityManager.getCurrentUser());
            }
            if (DBG) Log.d(TAG, "tryStartActivity: activities.size() = " + activities.size());
            if (activities.size() > 0) {
                if (DBG) Log.d(TAG, "tryStartActivity: currentUser");
                context.startActivityAsUser(rootIntent, UserHandle.CURRENT);

                int uid = -1;
                if (activities.size() == 1) {
                    uid = activities.get(0).activityInfo.applicationInfo.uid;
                } else {
                    NfcStatsLog.write(NfcStatsLog.NFC_READER_CONFLICT_OCCURRED);
                }
                NfcStatsLog.write(
                        NfcStatsLog.NFC_TAG_OCCURRED,
                        NfcStatsLog.NFC_TAG_OCCURRED__TYPE__APP_LAUNCH,
                        uid,
                        tag.getTechCodeList(),
                        BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                        "");
                return true;
            }
            // try other users when there is no Activity in current user to handle this intent
            List<UserHandle> userHandles = getCurrentActiveUserHandles();
            userHandles.remove(UserHandle.of(ActivityManager.getCurrentUser()));
            for (UserHandle uh : userHandles) {
                activities = queryNfcIntentActivitiesAsUser(packageManager, intent, uh);
                activities =
                        activities.stream()
                                .filter(activity -> activity.activityInfo.exported)
                                .collect(Collectors.toList());
                if (mIsTagAppPrefSupported) {
                    activities = checkPrefList(activities, uh.getIdentifier());
                }
                if (activities.size() > 0) {
                    if (DBG) Log.d(TAG, "tryStartActivity: other user");
                    rootIntent.putExtra(NfcRootActivity.EXTRA_LAUNCH_INTENT_USER_HANDLE, uh);
                    context.startActivityAsUser(rootIntent, uh);

                    int uid = -1;
                    if (activities.size() == 1) {
                        uid = activities.get(0).activityInfo.applicationInfo.uid;
                    } else {
                        NfcStatsLog.write(NfcStatsLog.NFC_READER_CONFLICT_OCCURRED);
                    }
                    NfcStatsLog.write(
                            NfcStatsLog.NFC_TAG_OCCURRED,
                            NfcStatsLog.NFC_TAG_OCCURRED__TYPE__APP_LAUNCH,
                            uid,
                            tag.getTechCodeList(),
                            BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                            "");
                    return true;
                }
            }
            return false;
        }

        boolean tryStartActivity(Intent intentToStart) {
            if (com.android.nfc.module.flags.Flags.nfcstack26q4Updates()
                    && mNfcOemExtensionCallback != null
                    && (NfcAdapter.ACTION_SHOW_NFC_RESOLVER.equals(intentToStart.getAction())
                            || (intentToStart.getComponent() != null
                                    && TechListChooserActivity.class
                                            .getName()
                                            .equals(
                                                    intentToStart
                                                            .getComponent()
                                                            .getClassName())))) {
                try {
                    mNfcOemExtensionCallback.onLaunchTechListChooserActivity(intentToStart);
                    return true;
                } catch (RemoteException e) {
                    Log.w(TAG, "failed to launch OEM resolver activity", e);
                }
            }
            // try current user if there is an Activity to handle this intent
            List<ResolveInfo> activities =
                    queryNfcIntentActivitiesAsUser(
                            packageManager,
                            intentToStart,
                            UserHandle.of(ActivityManager.getCurrentUser()));
            activities =
                    activities.stream()
                            .filter(activity -> activity.activityInfo.exported)
                            .filter(
                                    activity ->
                                            !isMutedApp(
                                                    activity.activityInfo.packageName,
                                                    ActivityManager.getCurrentUser()))
                            .collect(Collectors.toList());
            if (activities.size() > 0) {
                if (DBG) Log.d(TAG, "tryStartActivity: currentUser");
                rootIntent.putExtra(NfcRootActivity.EXTRA_LAUNCH_INTENT, intentToStart);
                context.startActivityAsUser(rootIntent, UserHandle.CURRENT);

                int uid = -1;
                if (activities.size() == 1) {
                    uid = activities.get(0).activityInfo.applicationInfo.uid;
                }
                NfcStatsLog.write(
                        NfcStatsLog.NFC_TAG_OCCURRED,
                        NfcStatsLog.NFC_TAG_OCCURRED__TYPE__APP_LAUNCH,
                        uid,
                        tag.getTechCodeList(),
                        BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                        "");
                return true;
            }
            // try other users when there is no Activity in current user to handle this intent
            List<UserHandle> userHandles = getCurrentActiveUserHandles();
            userHandles.remove(UserHandle.of(ActivityManager.getCurrentUser()));
            for (UserHandle uh : userHandles) {
                activities = queryNfcIntentActivitiesAsUser(packageManager, intentToStart, uh);
                activities =
                        activities.stream()
                                .filter(activity -> activity.activityInfo.exported)
                                .collect(Collectors.toList());
                if (mIsTagAppPrefSupported) {
                    activities = checkPrefList(activities, uh.getIdentifier());
                }
                if (activities.size() > 0) {
                    if (DBG) Log.d(TAG, "tryStartActivity: other user");
                    rootIntent.putExtra(NfcRootActivity.EXTRA_LAUNCH_INTENT, intentToStart);
                    rootIntent.putExtra(NfcRootActivity.EXTRA_LAUNCH_INTENT_USER_HANDLE, uh);
                    context.startActivityAsUser(rootIntent, uh);

                    int uid = -1;
                    if (activities.size() == 1) {
                        uid = activities.get(0).activityInfo.applicationInfo.uid;
                    }
                    NfcStatsLog.write(
                            NfcStatsLog.NFC_TAG_OCCURRED,
                            NfcStatsLog.NFC_TAG_OCCURRED__TYPE__APP_LAUNCH,
                            uid,
                            tag.getTechCodeList(),
                            BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                            "");
                    return true;
                }
            }
            return false;
        }

        List<UserHandle> getCurrentActiveUserHandles() {
            return getActiveUserHandles(UserHandle.of(ActivityManager.getCurrentUser()));
        }

        private List<UserHandle> getActiveUserHandles(UserHandle user) {
            UserManager um =
                    context.createContextAsUser(user, /* flags= */ 0)
                            .getSystemService(UserManager.class);
            if (um == null) {
                return Collections.emptyList();
            }
            List<UserHandle> enabledProfiles = um.getEnabledProfiles();
            if (enabledProfiles == null) {
                return Collections.emptyList();
            }
            List<UserHandle> luh = new ArrayList<UserHandle>(enabledProfiles);
            List<UserHandle> rluh = new ArrayList<UserHandle>();
            for (UserHandle uh : luh) {
                if (um.isQuietModeEnabled(uh)) {
                    rluh.add(uh);
                }
            }
            luh.removeAll(rluh);
            return luh;
        }

        private void logMuteApp(int uid) {
            int muteType;
            String action = intent.getAction();
            if (action == null) {
                action = "";
            }
            switch (action) {
                case NfcAdapter.ACTION_NDEF_DISCOVERED:
                    muteType = NfcStatsLog.NFC_TAG_OCCURRED__TYPE__APP_LAUNCH_NDEF_MUTE;
                    break;
                case NfcAdapter.ACTION_TECH_DISCOVERED:
                    muteType = NfcStatsLog.NFC_TAG_OCCURRED__TYPE__APP_LAUNCH_TECH_MUTE;
                    break;
                case NfcAdapter.ACTION_TAG_DISCOVERED:
                default:
                    muteType = NfcStatsLog.NFC_TAG_OCCURRED__TYPE__APP_LAUNCH_TAG_MUTE;
            }
            NfcStatsLog.write(
                    NfcStatsLog.NFC_TAG_OCCURRED,
                    muteType,
                    uid,
                    tag.getTechCodeList(),
                    BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                    "");
        }
    }

    /**
     * Returns:
     *
     * <ul>
     *   <li />DISPATCH_SUCCESS if dispatched to an activity,
     *   <li />DISPATCH_FAIL if no activities were found to dispatch to,
     *   <li />DISPATCH_UNLOCK if the tag was used to unlock the device
     * </ul>
     */
    public int dispatchTag(Tag tag) {
        PendingIntent overrideIntent;
        IntentFilter[] overrideFilters;
        String[][] overrideTechLists;
        String[] provisioningMimes;
        boolean provisioningOnly;
        NdefMessage message = null;
        Ndef ndef = Ndef.get(tag);

        if (DBG) Log.d(TAG, "dispatchTag");

        if (mIsTagAppPrefSupported) {
            mNfcAdapter = NfcAdapter.getDefaultAdapter(mContext.getApplicationContext());
        }

        synchronized (this) {
            overrideFilters = mOverrideFilters;
            overrideIntent = mOverrideIntent;
            overrideTechLists = mOverrideTechLists;
            provisioningOnly = mProvisioningOnly;
            provisioningMimes = mProvisioningMimes;
        }

        boolean screenUnlocked = false;
        if (!provisioningOnly
                && !mIsRetailDemoModeEnabled
                && mScreenStateHelper.checkScreenState()
                        != ScreenStateHelper.SCREEN_STATE_ON_UNLOCKED) {
            screenUnlocked = handleNfcUnlock(tag);
            if (!screenUnlocked) return DISPATCH_FAIL;
        }

        if (ndef != null) {
            message = ndef.getCachedNdefMessage();
        } else {
            NfcBarcode nfcBarcode = NfcBarcode.get(tag);
            if (nfcBarcode != null && nfcBarcode.getType() == NfcBarcode.TYPE_KOVIO) {
                message = decodeNfcBarcodeUri(nfcBarcode);
            }
        }

        if (DBG) Log.d(TAG, "dispatchTag: " + tag.toString() + " message: " + message);

        DispatchInfo dispatch =
                new DispatchInfo(mContext, mNfcInjector, tag, message, mNfcOemExtensionCallback);

        resumeAppSwitches();

        if (tryOverrides(
                dispatch, tag, message, overrideIntent, overrideFilters, overrideTechLists)) {
            NfcStatsLog.write(
                    NfcStatsLog.NFC_TAG_OCCURRED,
                    NfcStatsLog.NFC_TAG_OCCURRED__TYPE__FOREGROUND_DISPATCH,
                    mForegroundUid,
                    tag.getTechCodeList(),
                    BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                    "");
            return screenUnlocked ? DISPATCH_UNLOCK : DISPATCH_SUCCESS;
        }

        if (tryOemPackage(tag, message)) {
            return screenUnlocked ? DISPATCH_UNLOCK : DISPATCH_SUCCESS_OEM;
        }

        if (tryPeripheralHandover(message, tag)) {
            if (DBG) Log.i(TAG, "dispatchTag: matched BT HANDOVER");
            return screenUnlocked ? DISPATCH_UNLOCK : DISPATCH_SUCCESS;
        }

        if (NfcWifiProtectedSetup.tryNfcWifiSetup(ndef, mContext, mNfcOemExtensionCallback)) {
            if (DBG) Log.i(TAG, "dispatchTag: matched NFC WPS TOKEN");
            NfcStatsLog.write(
                    NfcStatsLog.NFC_TAG_OCCURRED,
                    NfcStatsLog.NFC_TAG_OCCURRED__TYPE__WIFI_CONNECT,
                    -1,
                    tag.getTechCodeList(),
                    BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                    "");
            return screenUnlocked ? DISPATCH_UNLOCK : DISPATCH_SUCCESS;
        }

        if (provisioningOnly) {
            NfcStatsLog.write(
                    NfcStatsLog.NFC_TAG_OCCURRED,
                    NfcStatsLog.NFC_TAG_OCCURRED__TYPE__PROVISION,
                    -1,
                    tag.getTechCodeList(),
                    BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                    "");
            if (message == null) {
                // We only allow NDEF-message dispatch in provisioning mode
                return DISPATCH_FAIL;
            }
            // Restrict to mime-types in allowlist.
            String ndefMimeType = message.getRecords()[0].toMimeType();
            if (provisioningMimes == null
                    || !(Arrays.asList(provisioningMimes).contains(ndefMimeType))) {
                Log.e(TAG, "dispatchTag: Dropping NFC intent in provisioning mode.");
                return DISPATCH_FAIL;
            }
        }

        if (tryNdef(dispatch, message, provisioningOnly)) {
            return screenUnlocked ? DISPATCH_UNLOCK : DISPATCH_SUCCESS;
        }

        if (provisioningOnly) {
            return DISPATCH_FAIL;
        }

        if (screenUnlocked) {
            // We only allow NDEF-based mimeType matching in case of an unlock
            return DISPATCH_UNLOCK;
        }

        // Only allow NDEF-based mimeType matching for unlock tags
        if (tryTech(dispatch, tag)) {
            return DISPATCH_SUCCESS;
        }

        dispatch.setTagIntent();
        if (dispatch.tryStartActivitySafer()) {
            if (DBG) Log.i(TAG, "dispatchTag: matched TAG");
            return DISPATCH_SUCCESS;
        }

        if (DBG) Log.i(TAG, "dispatchTag: no match");
        NfcStatsLog.write(
                NfcStatsLog.NFC_TAG_OCCURRED,
                NfcStatsLog.NFC_TAG_OCCURRED__TYPE__OTHERS,
                -1,
                tag.getTechCodeList(),
                BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                "");
        return DISPATCH_FAIL;
    }

    private boolean handleNfcUnlock(Tag tag) {
        return mNfcUnlockManager.tryUnlock(tag);
    }

    /**
     * Checks for the presence of a URL stored in a tag with tech NfcBarcode. If found, decodes URL
     * and returns NdefMessage message containing an NdefRecord containing the decoded URL. If not
     * found, returns null.
     *
     * <p>URLs are decoded as follows:
     *
     * <p>Ignore first byte (which is 0x80 ORd with a manufacturer ID, corresponding to ISO/IEC
     * 7816-6). The second byte describes the payload data format. There are four defined data
     * format values that identify URL data. Depending on the data format value, the associated
     * prefix is appended to the URL data:
     *
     * <p>0x01: URL with "http://www." prefix 0x02: URL with "https://www." prefix 0x03: URL with
     * "http://" prefix 0x04: URL with "https://" prefix
     *
     * <p>Other data format values do not identify URL data and are not handled by this function.
     * URL payload is encoded in US-ASCII, following the limitations defined in RFC3987. see
     * http://www.ietf.org/rfc/rfc3987.txt
     *
     * <p>The final two bytes of a tag with tech NfcBarcode are always reserved for CRC data, and
     * are therefore not part of the payload. They are ignored in the decoding of a URL.
     *
     * <p>The default assumption is that the URL occupies the entire payload of the NfcBarcode ID
     * and all bytes of the NfcBarcode payload are decoded until the CRC (final two bytes) is
     * reached. However, the OPTIONAL early terminator byte 0xfe can be used to signal an early end
     * of the URL. Once this function reaches an early terminator byte 0xfe, URL decoding stops and
     * the NdefMessage is created and returned. Any payload data after the first early terminator
     * byte is ignored for the purposes of URL decoding.
     */
    private NdefMessage decodeNfcBarcodeUri(NfcBarcode nfcBarcode) {
        final byte URI_PREFIX_HTTP_WWW = (byte) 0x01; // "http://www."
        final byte URI_PREFIX_HTTPS_WWW = (byte) 0x02; // "https://www."
        final byte URI_PREFIX_HTTP = (byte) 0x03; // "http://"
        final byte URI_PREFIX_HTTPS = (byte) 0x04; // "https://"

        NdefMessage message = null;
        byte[] tagId = nfcBarcode.getTag().getId();
        // All tags of NfcBarcode technology and Kovio type have lengths of a multiple of 16 bytes
        if (tagId.length >= 4
                && (tagId[1] == URI_PREFIX_HTTP_WWW
                        || tagId[1] == URI_PREFIX_HTTPS_WWW
                        || tagId[1] == URI_PREFIX_HTTP
                        || tagId[1] == URI_PREFIX_HTTPS)) {
            // Look for optional URI terminator (0xfe), used to indicate the end of a URI prior to
            // the end of the full NfcBarcode payload. No terminator means that the URI occupies the
            // entire length of the payload field. Exclude checking the CRC in the final two bytes
            // of the NfcBarcode tagId.
            int end = 2;
            for (; end < tagId.length - 2; end++) {
                if (tagId[end] == (byte) 0xfe) {
                    break;
                }
            }
            byte[] payload = new byte[end - 1]; // Skip also first byte (manufacturer ID)
            System.arraycopy(tagId, 1, payload, 0, payload.length);
            NdefRecord uriRecord =
                    new NdefRecord(NdefRecord.TNF_WELL_KNOWN, NdefRecord.RTD_URI, tagId, payload);
            message = new NdefMessage(uriRecord);
        }
        return message;
    }

    boolean tryOverrides(
            DispatchInfo dispatch,
            Tag tag,
            NdefMessage message,
            PendingIntent overrideIntent,
            IntentFilter[] overrideFilters,
            String[][] overrideTechLists) {
        if (overrideIntent == null) {
            return false;
        }
        Intent intent;
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS);
        Bundle optionsBundle = options.toBundle();

        // NDEF
        if (message != null) {
            intent = dispatch.setNdefIntent();
            if (intent != null
                    && isFilterMatch(intent, overrideFilters, overrideTechLists != null)) {
                try {
                    overrideIntent.send(
                            mContext, Activity.RESULT_OK, intent, null, null, null, optionsBundle);
                    if (DBG) Log.i(TAG, "tryOverrides: matched NDEF override");
                    return true;
                } catch (CanceledException e) {
                    Log.e(TAG, "tryOverrides: sendIntent failed", e);
                    return false;
                }
            }
        }

        // TECH
        intent = dispatch.setTechIntent();
        if (isTechMatch(tag, overrideTechLists)) {
            try {
                overrideIntent.send(
                        mContext, Activity.RESULT_OK, intent, null, null, null, optionsBundle);
                if (DBG) Log.i(TAG, "tryOverrides: matched TECH override");
                return true;
            } catch (CanceledException e) {
                Log.e(TAG, "tryOverrides: sendIntent failed", e);
                return false;
            }
        }

        // TAG
        intent = dispatch.setTagIntent();
        if (isFilterMatch(intent, overrideFilters, overrideTechLists != null)) {
            try {
                overrideIntent.send(
                        mContext, Activity.RESULT_OK, intent, null, null, null, optionsBundle);
                if (DBG) Log.i(TAG, "tryOverrides: matched TAG override");
                return true;
            } catch (CanceledException e) {
                Log.e(TAG, "tryOverrides: sendIntent failed", e);
                return false;
            }
        }
        return false;
    }

    boolean isFilterMatch(Intent intent, IntentFilter[] filters, boolean hasTechFilter) {
        if (filters != null) {
            for (IntentFilter filter : filters) {
                if (filter.match(mContentResolver, intent, false, TAG) >= 0) {
                    return true;
                }
            }
        } else if (!hasTechFilter) {
            return true; // always match if both filters and techlists are null
        }
        return false;
    }

    boolean isTechMatch(Tag tag, String[][] techLists) {
        if (techLists == null) {
            return false;
        }

        String[] tagTechs = tag.getTechList();
        Arrays.sort(tagTechs);
        for (String[] filterTechs : techLists) {
            if (filterMatch(tagTechs, filterTechs)) {
                return true;
            }
        }
        return false;
    }

    boolean tryOemPackage(Tag tag, NdefMessage message) {
        if (message == null || mNfcOemExtensionCallback == null) {
            return false;
        }
        return receiveOemCallbackResult(tag, message);
    }

    private String getAidFromGestureTag(Tag tag) {
        if (tag == null) return null;

        Bundle ndefExtras = tag.getTechExtras(TagTechnology.NDEF);
        if (ndefExtras != null) {
            return ndefExtras.getString(NfcAdapter.EXTRA_AID);
        }
        return null;
    }

    boolean tryActivityOrLaunchAppStore(
            DispatchInfo dispatch, List<String> packages, boolean isAar) {
        return tryActivityOrLaunchAppStore(dispatch, packages, isAar, false);
    }

    boolean tryActivityOrLaunchAppStore(
            DispatchInfo dispatch, List<String> packages, boolean isAar, boolean provisioningOnly) {
        for (String pkg : packages) {
            dispatch.intent.setPackage(pkg);
            if (dispatch.tryStartActivitySafer()) {
                if (DBG) {
                    if (isAar) {
                        Log.i(TAG, "tryActivityOrLaunchAppStore: matched AAR to NDEF");
                    } else {
                        Log.i(TAG, "tryActivityOrLaunchAppStore: matched OEM to NDEF");
                    }
                }
                return true;
            }
        }

        if (provisioningOnly) {
            return false;
        }

        List<UserHandle> luh = dispatch.getCurrentActiveUserHandles();
        // Try to perform regular launch of the first Application Record
        if (packages.size() > 0) {
            String firstPackage = packages.get(0);
            if (dispatch.isMutedApp(firstPackage)) {
                if (DBG) Log.d(TAG, "tryActivityOrLaunchAppStore: mute:" + firstPackage);
                return false;
            }
            PackageManager pm;
            for (UserHandle uh : luh) {
                try {
                    pm = mContext.createPackageContextAsUser("android", 0, uh).getPackageManager();
                } catch (NameNotFoundException e) {
                    Log.e(
                            TAG,
                            "tryActivityOrLaunchAppStore: "
                                    + "Could not create user package context");
                    return false;
                }
                Intent appLaunchIntent = pm.getLaunchIntentForPackage(firstPackage);
                if (appLaunchIntent != null) {
                    Tag tag = dispatch.tag;
                    appLaunchIntent.putExtra(NfcAdapter.EXTRA_TAG, tag);
                    String aid = getAidFromGestureTag(tag);
                    if (aid != null) {
                        appLaunchIntent.putExtra(NfcAdapter.EXTRA_AID, aid);
                    }
                    ResolveInfo ri = pm.resolveActivity(appLaunchIntent, 0);
                    if (ri != null
                            && ri.activityInfo != null
                            && ri.activityInfo.exported
                            && dispatch.tryStartActivity(appLaunchIntent)) {
                        if (DBG) {
                            if (isAar) {
                                Log.i(
                                        TAG,
                                        "tryActivityOrLaunchAppStore: "
                                                + "matched AAR to application launch");
                            } else {
                                Log.i(
                                        TAG,
                                        "tryActivityOrLaunchAppStore: "
                                                + "matched OEM to application launch");
                            }
                        }
                        return true;
                    }
                }
            }

            Intent marketIntent = null;
            if (isAar) {
                marketIntent = getAppSearchIntent(firstPackage);
            } else {
                marketIntent = getOemAppSearchIntent(firstPackage);
            }
            if (marketIntent != null && dispatch.tryStartActivity(marketIntent)) {
                if (DBG) {
                    if (isAar) {
                        Log.i(TAG, "tryActivityOrLaunchAppStore: matched AAR to market launch");
                    } else {
                        Log.i(TAG, "tryActivityOrLaunchAppStore: matched OEM to market launch");
                    }
                }
                return true;
            }
        }
        return false;
    }

    boolean tryNdef(DispatchInfo dispatch, NdefMessage message) {
        return tryNdef(dispatch, message, false);
    }

    boolean tryNdef(DispatchInfo dispatch, NdefMessage message, boolean provisioningOnly) {
        if (message == null) {
            return false;
        }
        Intent intent = dispatch.setNdefIntent();

        // Bail out if the intent does not contain filterable NDEF data
        if (intent == null) return false;

        if (DBG) {
            Log.d(TAG, "tryNdef: message: " + message.toString());
        }

        // App records must not be used to open web links without confirmation.
        if (dispatch.isWebIntent()) {
            dispatch.setViewIntent();
            if (dispatch.isVerifiedAppLink()) {
                // TODO(b/529748336): Support launching verified App Links in
                // secondary/work profiles.
                if (dispatch.tryStartActivity()) {
                    if (DBG) Log.i(TAG, "tryNdef: matched verified App Link");
                    return true;
                }
            }
            if (dispatch.hasIntentReceiver()) {
                if (showWebLinkConfirmation(dispatch)) {
                    if (DBG) Log.i(TAG, "tryNdef: matched Web link - prompting user");
                    NfcStatsLog.write(
                            NfcStatsLog.NFC_TAG_OCCURRED,
                            NfcStatsLog.NFC_TAG_OCCURRED__TYPE__URL,
                            -1,
                            dispatch.tag.getTechCodeList(),
                            BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED,
                            "");
                    return true;
                }
                return false;
            }
            dispatch.setNdefIntent();
        }

        // Try to start AAR activity (OEM proprietary format) with matching filter
        List<String> oemPackages = extractOemPackages(message);
        if (oemPackages.size() > 0) {
            return tryActivityOrLaunchAppStore(dispatch, oemPackages, false, provisioningOnly);
        }

        // Try to start AAR activity with matching filter
        List<String> aarPackages = extractAarPackages(message);
        if (aarPackages.size() > 0) {
            return tryActivityOrLaunchAppStore(dispatch, aarPackages, true, provisioningOnly);
        }

        List<UserHandle> luh = dispatch.getCurrentActiveUserHandles();

        // regular launch
        dispatch.intent.setPackage(null);

        for (UserHandle uh : luh) {
            try {
                PackageManager pm =
                        mContext.createPackageContextAsUser("android", 0, uh).getPackageManager();
                ResolveInfo ri = pm.resolveActivity(intent, 0);

                if (ri != null
                        && ri.activityInfo != null
                        && ri.activityInfo.exported
                        && dispatch.tryStartActivitySafer()) {
                    if (DBG) Log.i(TAG, "tryNdef: matched NDEF");
                    return true;
                }
            } catch (NameNotFoundException ignore) {
                Log.e(TAG, "tryNdef: Could not create user package context");
            }
        }
        if (DBG) Log.i(TAG, "tryNdef: No match NDEF");
        return false;
    }

    static List<String> extractAarPackages(NdefMessage message) {
        List<String> aarPackages = new LinkedList<String>();
        for (NdefRecord record : message.getRecords()) {
            String pkg = checkForAar(record);
            if (pkg != null) {
                aarPackages.add(pkg);
            }
        }
        return aarPackages;
    }

    Intent getOemAppSearchIntent(String firstPackage) {
        if (mNfcOemExtensionCallback != null) {
            CountDownLatch latch = new CountDownLatch(1);
            NfcCallbackResultReceiver.OnReceiveResultListener listener =
                    new NfcCallbackResultReceiver.OnReceiveResultListener();
            ResultReceiver receiver = new NfcCallbackResultReceiver(latch, listener);
            try {
                mNfcOemExtensionCallback.onGetOemAppSearchIntent(List.of(firstPackage), receiver);
            } catch (RemoteException remoteException) {
                return null;
            }
            try {
                boolean success =
                        latch.await(WAIT_FOR_OEM_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (!success) {
                    return null;
                } else {
                    Bundle bundle = listener.getResultData();
                    return bundle.getParcelable("intent", Intent.class);
                }
            } catch (InterruptedException ie) {
                return null;
            }
        }
        return null;
    }

    boolean tryTech(DispatchInfo dispatch, Tag tag) {
        dispatch.setTechIntent();

        String[] tagTechs = tag.getTechList();
        Arrays.sort(tagTechs);

        // Standard tech dispatch path
        ArrayList<ResolveInfo> matches = new ArrayList<ResolveInfo>();
        List<ComponentInfo> registered = mTechListFilters.getComponents();

        PackageManager pm;
        List<UserHandle> luh = dispatch.getCurrentActiveUserHandles();

        for (UserHandle uh : luh) {
            try {
                pm = mContext.createPackageContextAsUser("android", 0, uh).getPackageManager();
            } catch (NameNotFoundException e) {
                Log.e(TAG, "tryTech: Could not create user package context");
                return false;
            }
            // Collect AppNames to notify user about App launch for the first time
            List<String> allowAppNames = new ArrayList<>();
            List<String> muteAppNames = new ArrayList<>();
            // Check each registered activity to see if it matches
            for (ComponentInfo info : registered) {
                // Don't allow wild card matching
                if (filterMatch(tagTechs, info.techs) && isComponentEnabled(pm, info.resolveInfo)) {
                    // Add the activity as a match if it's not already in the list
                    // Check if exported flag is not explicitly set to false to prevent
                    // SecurityExceptions.
                    if (!matches.contains(info.resolveInfo)
                            && info.resolveInfo.activityInfo.exported
                            && isMatchAdditionalActivityFilters(info.resolveInfo)) {
                        if (!mIsTagAppPrefSupported) {
                            matches.add(info.resolveInfo);
                        } else {
                            String pkgName = info.resolveInfo.activityInfo.packageName;
                            String appName =
                                    mContext.getPackageManager()
                                            .getApplicationLabel(
                                                    info.resolveInfo.activityInfo.applicationInfo)
                                            .toString();
                            int userId = uh.getIdentifier();
                            Map<String, Boolean> preflist =
                                    mNfcAdapter.getTagIntentAppPreferenceForUser(userId);
                            if (preflist.getOrDefault(pkgName, true)) {
                                if (!preflist.containsKey(pkgName)) {
                                    if (info.resolveInfo
                                                    .activityInfo
                                                    .applicationInfo
                                                    .targetSdkVersion
                                            <= Build.VERSION_CODES.BAKLAVA) {
                                        if (DBG) Log.d(TAG, "tryTech: allow: " + pkgName);
                                        matches.add(info.resolveInfo);
                                        mNfcAdapter.setTagIntentAppPreferenceForUser(
                                                userId, pkgName, true);
                                        allowAppNames.add(appName);
                                    } else {
                                        if (DBG) Log.d(TAG, "tryTech: mute: " + pkgName);
                                        mNfcAdapter.setTagIntentAppPreferenceForUser(
                                                userId, pkgName, false);
                                        muteAppNames.add(appName);
                                    }
                                } else {
                                    matches.add(info.resolveInfo);
                                    if (DBG) Log.d(TAG, "tryTech: allow:" + pkgName);
                                }
                            } else {
                                if (DBG) Log.d(TAG, "tryTech: mute:" + pkgName);
                            }
                        }
                    }
                }
            }
            showTagAppNotifications(mContext, mNfcInjector, uh, allowAppNames, muteAppNames);
        }

        if (matches.size() == 1) {
            // Single match, launch directly
            ResolveInfo info = matches.get(0);
            dispatch.intent.setClassName(info.activityInfo.packageName, info.activityInfo.name);
            if (dispatch.tryStartActivity()) {
                if (DBG) Log.i(TAG, "tryTech: matched single TECH");
                return true;
            }
            dispatch.intent.setComponent(null);
        } else if (matches.size() > 1) {
            // Multiple matches, show a custom activity chooser dialog
            Intent intent;
            if (enableNfcMainline()) {
                intent = createNfcResolverIntent(dispatch.intent, null, matches);
            } else {
                intent = new Intent(mContext, TechListChooserActivity.class);
                intent.putExtra(Intent.EXTRA_INTENT, dispatch.intent);
                intent.putParcelableArrayListExtra(
                        TechListChooserActivity.EXTRA_RESOLVE_INFOS, matches);
            }
            if (DBG) Log.i(TAG, "tryTech: matched multiple TECH");
            NfcStatsLog.write(NfcStatsLog.NFC_READER_CONFLICT_OCCURRED);
            return dispatch.tryStartActivity(intent);
        }
        return false;
    }

    private String getPeripheralName(HandoverDataParser.BluetoothHandoverData handover) {
        if (!TextUtils.isEmpty(handover.name)) {
            return handover.name;
        }
        // If name is empty in the handover data, use a generic name.
        return mContext.getResources().getString(R.string.device);
    }

    public boolean tryPeripheralHandover(NdefMessage m, Tag tag) {
        if (m == null || !mDeviceSupportsBluetooth) return false;
        if (DBG) Log.d(TAG, "tryPeripheralHandover: " + m.toString());

        HandoverDataParser.BluetoothHandoverData handover = mHandoverDataParser.parseBluetooth(m);
        if (handover == null || !handover.valid) return false;
        UserManager um = mContext.getSystemService(UserManager.class);
        if (um.hasUserRestrictionForUser(
                UserManager.DISALLOW_CONFIG_BLUETOOTH,
                // hasUserRestriction does not support UserHandle.CURRENT
                UserHandle.of(ActivityManager.getCurrentUser()))) {
            return false;
        }

        Intent intent = new Intent(mContext, PeripheralHandoverService.class);
        intent.putExtra(PeripheralHandoverService.EXTRA_PERIPHERAL_DEVICE, handover.device);
        intent.putExtra(
                PeripheralHandoverService.EXTRA_PERIPHERAL_NAME, getPeripheralName(handover));
        intent.putExtra(PeripheralHandoverService.EXTRA_PERIPHERAL_TRANSPORT, handover.transport);
        if (handover.oobData != null) {
            intent.putExtra(PeripheralHandoverService.EXTRA_PERIPHERAL_OOB_DATA, handover.oobData);
        }
        if (handover.uuids != null) {
            intent.putExtra(PeripheralHandoverService.EXTRA_PERIPHERAL_UUIDS, handover.uuids);
        }
        if (handover.btClass != null) {
            intent.putExtra(PeripheralHandoverService.EXTRA_PERIPHERAL_CLASS, handover.btClass);
        }
        intent.putExtra(PeripheralHandoverService.EXTRA_BT_ENABLED, mBluetoothEnabledByNfc.get());
        intent.putExtra(PeripheralHandoverService.EXTRA_CLIENT, mMessenger);
        if (com.android.nfc.module.flags.Flags.nfcstack26q4Updates()
                && mNfcOemExtensionCallback != null) {
            Bundle bundle = new Bundle();
            bundle.putBinder("oem_callback", mNfcOemExtensionCallback.asBinder());
            intent.putExtras(bundle);
        }
        Context contextAsUser =
                mContext.createContextAsUser(
                        UserHandle.of(ActivityManager.getCurrentUser()), /* flags= */ 0);
        contextAsUser.startService(intent);

        int btClass = BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED;
        String btName = "";
        if (handover.btClass != null) {
            if (DBG) {
                Log.d(
                        TAG,
                        "tryPeripheralHandover: handover.btClass: "
                                + handover.btClass.getMajorDeviceClass());
            }
            btClass = handover.btClass.getMajorDeviceClass();

            Set<Integer> knownBtClasses =
                    Set.of(
                            BluetoothProtoEnums.MAJOR_CLASS_MISC,
                            BluetoothProtoEnums.MAJOR_CLASS_COMPUTER,
                            BluetoothProtoEnums.MAJOR_CLASS_PHONE,
                            BluetoothProtoEnums.MAJOR_CLASS_NETWORKING,
                            BluetoothProtoEnums.MAJOR_CLASS_AUDIO_VIDEO,
                            BluetoothProtoEnums.MAJOR_CLASS_PERIPHERAL,
                            BluetoothProtoEnums.MAJOR_CLASS_IMAGING,
                            BluetoothProtoEnums.MAJOR_CLASS_WEARABLE,
                            BluetoothProtoEnums.MAJOR_CLASS_TOY,
                            BluetoothProtoEnums.MAJOR_CLASS_HEALTH);

            if (!knownBtClasses.contains(btClass)) {
                // invalid values out of defined enum
                btClass = BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED;

            } else if (btClass != BluetoothProtoEnums.MAJOR_CLASS_UNCATEGORIZED
                    && btClass != BluetoothProtoEnums.MAJOR_CLASS_HEALTH) {
                // do not collect names for HEALTH and UNKNOWN
                if (DBG) Log.d(TAG, "tryPeripheralHandover: handover.name: " + handover.name);
                btName = handover.name;
            }
        }

        NfcStatsLog.write(
                NfcStatsLog.NFC_TAG_OCCURRED,
                NfcStatsLog.NFC_TAG_OCCURRED__TYPE__BT_PAIRING,
                -1,
                tag.getTechCodeList(),
                btClass,
                btName);

        return true;
    }

    /**
     * Tells the ActivityManager to resume allowing app switches.
     *
     * <p>If the current app called stopAppSwitches() then our startActivity() can be delayed for
     * several seconds. This happens with the default home screen. As a system service we can
     * override this behavior with resumeAppSwitches().
     */
    void resumeAppSwitches() {
        //// Should be auto resumed after S
        // try {
        //     mIActivityManager.resumeAppSwitches();
        // } catch (RemoteException e) { }
    }

    /** Returns true if the tech list filter matches the techs on the tag */
    boolean filterMatch(String[] tagTechs, String[] filterTechs) {
        if (filterTechs == null || filterTechs.length == 0) return false;

        for (String tech : filterTechs) {
            if (Arrays.binarySearch(tagTechs, tech) < 0) {
                return false;
            }
        }
        return true;
    }

    static String checkForAar(NdefRecord record) {
        if (record.getTnf() == NdefRecord.TNF_EXTERNAL_TYPE
                && Arrays.equals(record.getType(), NdefRecord.RTD_ANDROID_APP)) {
            return new String(record.getPayload(), StandardCharsets.US_ASCII);
        }
        return null;
    }

    /**
     * Returns an intent that can be used to find an application not currently installed on the
     * device.
     */
    static Intent getAppSearchIntent(String pkg) {
        Intent market = new Intent(Intent.ACTION_VIEW);
        market.setData(Uri.parse("market://details?id=" + pkg));
        return market;
    }

    static boolean isComponentEnabled(PackageManager pm, ResolveInfo info) {
        boolean enabled = false;
        ComponentName compname =
                new ComponentName(info.activityInfo.packageName, info.activityInfo.name);
        try {
            // Note that getActivityInfo() will internally call
            // isEnabledLP() to determine whether the component
            // enabled. If it's not, null is returned.
            if (pm.getActivityInfo(compname, 0) != null) {
                enabled = true;
            }
        } catch (PackageManager.NameNotFoundException e) {
            enabled = false;
        }
        if (!enabled) {
            Log.d(TAG, "isComponentEnabled: Component not enabled: " + compname);
        }
        return enabled;
    }

    boolean showWebLinkConfirmation(DispatchInfo dispatch) {
        // This process runs as user 0, notifications are shown only to the user they're posted to.
        UserHandle currentUser = UserHandle.of(ActivityManager.getCurrentUser());
        Context userContext = mContext.createContextAsUser(currentUser, /* flags= */ 0);
        // The link can be handled only by another profile of the current user, e.g. a work profile.
        UserHandle linkUser = dispatch.getIntentReceiverUser(currentUser);
        dispatch.rootIntent.putExtra(NfcRootActivity.EXTRA_LAUNCH_INTENT_USER_HANDLE, linkUser);
        PendingIntent pIntent =
                PendingIntent.getActivity(
                        mContext.createContextAsUser(linkUser, /* flags= */ 0),
                        0,
                        dispatch.rootIntent,
                        PendingIntent.FLAG_ONE_SHOT
                                | PendingIntent.FLAG_IMMUTABLE
                                | PendingIntent.FLAG_UPDATE_CURRENT);
        mNfcInjector
                .createNfcWeblinkNotification(userContext, dispatch.getUri(), pIntent)
                .startNotification();
        return true;
    }

    void dump(FileDescriptor fd, PrintWriter pw, String[] args) {
        synchronized (this) {
            pw.println("mOverrideIntent=" + mOverrideIntent);
            pw.println("mOverrideFilters=" + Arrays.toString(mOverrideFilters));
            pw.println("mOverrideTechLists=" + Arrays.deepToString(mOverrideTechLists));
            mTechListFilters.dump(fd, pw, args);
        }
    }

    void dumpDebug(ProtoOutputStream proto) {
        proto.write(NfcDispatcherProto.DEVICE_SUPPORTS_BLUETOOTH, mDeviceSupportsBluetooth);
        proto.write(NfcDispatcherProto.BLUETOOTH_ENABLED_BY_NFC, mBluetoothEnabledByNfc.get());

        synchronized (this) {
            proto.write(NfcDispatcherProto.PROVISIONING_ONLY, mProvisioningOnly);
            if (mOverrideTechLists != null) {
                StringJoiner techListsJoiner = new StringJoiner(System.lineSeparator());
                for (String[] list : mOverrideTechLists) {
                    techListsJoiner.add(Arrays.toString(list));
                }
                proto.write(NfcDispatcherProto.OVERRIDE_TECH_LISTS, techListsJoiner.toString());
            }
            if (mOverrideIntent != null) {
                Utils.dumpDebugPendingIntent(
                        mOverrideIntent, proto, NfcDispatcherProto.OVERRIDE_INTENT);
            }
            if (mOverrideFilters != null) {
                for (IntentFilter filter : mOverrideFilters) {
                    Utils.dumpDebugIntentFilter(filter, proto, NfcDispatcherProto.OVERRIDE_FILTERS);
                }
            }
        }
    }

    private class MessageHandler extends Handler {
        @Override
        public void handleMessage(Message msg) {
            if (DBG) Log.d(TAG, "handleMessage: msg=" + msg);

            switch (msg.what) {
                case PeripheralHandoverService.MSG_HEADSET_CONNECTED:
                case PeripheralHandoverService.MSG_HEADSET_NOT_CONNECTED:
                    mBluetoothEnabledByNfc.set(msg.arg1 != 0);
                    break;
                default:
                    break;
            }
        }
    }

    @VisibleForTesting
    public Handler getHandler() {
        return mMessageHandler;
    }

    final BroadcastReceiver mBluetoothStatusReceiver =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String action = intent.getAction();
                    if (action.equals(BluetoothAdapter.ACTION_STATE_CHANGED)) {
                        handleBluetoothStateChanged(intent);
                    }
                }

                private void handleBluetoothStateChanged(Intent intent) {
                    int state =
                            intent.getIntExtra(
                                    BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
                    if (state == BluetoothAdapter.STATE_OFF) {
                        mBluetoothEnabledByNfc.set(false);
                    }
                }
            };

    List<String> extractOemPackages(NdefMessage message) {
        if (mNfcOemExtensionCallback != null) {
            CountDownLatch latch = new CountDownLatch(1);
            NfcCallbackResultReceiver.OnReceiveResultListener listener =
                    new NfcCallbackResultReceiver.OnReceiveResultListener();
            ResultReceiver receiver = new NfcCallbackResultReceiver(latch, listener);
            try {
                mNfcOemExtensionCallback.onExtractOemPackages(message, receiver);
            } catch (RemoteException remoteException) {
                return new LinkedList<String>();
            }
            try {
                boolean success =
                        latch.await(WAIT_FOR_OEM_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (!success) {
                    return new LinkedList<String>();
                } else {
                    Bundle bundle = listener.getResultData();
                    String[] packageNames = bundle.getStringArray("packageNames");
                    if (packageNames != null) {
                        return List.of(packageNames);
                    }
                }
            } catch (InterruptedException ie) {
                return new LinkedList<String>();
            }
        }
        return new LinkedList<String>();
    }

    boolean receiveOemCallbackResult(Tag tag, NdefMessage message) {
        if (mNfcOemExtensionCallback == null) {
            return false;
        }
        CountDownLatch latch = new CountDownLatch(1);
        NfcCallbackResultReceiver.OnReceiveResultListener listener =
                new NfcCallbackResultReceiver.OnReceiveResultListener();
        ResultReceiver receiver = new NfcCallbackResultReceiver(latch, listener);
        try {
            mNfcOemExtensionCallback.onNdefMessage(tag, message, receiver);
        } catch (RemoteException remoteException) {
            return false;
        }
        try {
            boolean success = latch.await(WAIT_FOR_OEM_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (!success) {
                return false;
            } else {
                return listener.getResultCode() == 1;
            }
        } catch (InterruptedException ie) {
            return false;
        }
    }
}

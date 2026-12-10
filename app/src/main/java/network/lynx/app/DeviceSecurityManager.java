package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

public class DeviceSecurityManager {

    private static final String TAG = "DeviceSecurityManager";
    private static volatile DeviceSecurityManager instance;
    private final Context context;
    private final SharedPreferences prefs;
    private final String deviceId;

    public interface DeviceCheckCallback {
        void onVerified(boolean isMultiAccountFlagged);
    }

    private DeviceSecurityManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences("lynx_device_security", Context.MODE_PRIVATE);
        this.deviceId = resolveDeviceId();
    }

    public static DeviceSecurityManager getInstance(Context context) {
        if (instance == null) {
            synchronized (DeviceSecurityManager.class) {
                if (instance == null) {
                    instance = new DeviceSecurityManager(context);
                }
            }
        }
        return instance;
    }

    private String resolveDeviceId() {
        String id = prefs.getString("hardware_device_id", null);
        if (id == null || id.isEmpty()) {
            try {
                id = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
            } catch (Exception ignored) {}
            if (id == null || id.isEmpty() || "9774d56d682e549c".equals(id)) {
                id = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            }
            prefs.edit().putString("hardware_device_id", id).apply();
        }
        return id;
    }

    public String getDeviceId() {
        return deviceId;
    }

    /**
     * Checks if this device is already bound to another UID.
     * Flags multiAccountFlag: true if multiple accounts share this device.
     */
    public void verifyDeviceAndRegister(@NonNull String uid, @NonNull DeviceCheckCallback callback) {
        DatabaseReference devicesRef = FirebaseDatabase.getInstance().getReference("devices").child(deviceId);
        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(uid);

        // Claim the device with a write instead of reading who owns it. The rules accept
        // devices/{id} = uid only if the entry is empty or already ours, and the server decides
        // that, so a stale offline-cache copy can't make the real owner look like a second
        // account (reads here were answered from the cache and flagged the owner on every start).
        devicesRef.setValue(uid, (error, ref) -> {
            if (error == null) {
                userRef.child("deviceId").setValue(deviceId);
                prefs.edit().putBoolean("is_multi_account", false).apply();
                callback.onVerified(false);
            } else if (error.getCode() == DatabaseError.PERMISSION_DENIED) {
                // Device already registered to a different account.
                Log.w(TAG, "Multi-account detected on device " + deviceId);
                userRef.child("multiAccountFlag").setValue(true);
                userRef.child("deviceId").setValue(deviceId);
                prefs.edit().putBoolean("is_multi_account", true).apply();
                callback.onVerified(true);
            } else {
                Log.w(TAG, "Device verification skipped: " + error.getMessage());
                callback.onVerified(false);
            }
        });
    }

    public boolean isMultiAccountFlaggedLocally() {
        return prefs.getBoolean("is_multi_account", false);
    }
}

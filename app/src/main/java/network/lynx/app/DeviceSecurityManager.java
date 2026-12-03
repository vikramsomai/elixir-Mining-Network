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

        devicesRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                String boundUid = snapshot.getValue(String.class);

                if (boundUid == null) {
                    // First time device is registered: link to this uid
                    devicesRef.setValue(uid, (error, ref) -> {
                        if (error != null) {
                            Log.w(TAG, "devicesRef write notice: " + error.getMessage());
                        }
                    });
                    userRef.child("deviceId").setValue(deviceId);
                    prefs.edit().putBoolean("is_multi_account", false).apply();
                    callback.onVerified(false);
                } else if (boundUid.equals(uid)) {
                    // Correct matching account
                    userRef.child("deviceId").setValue(deviceId);
                    prefs.edit().putBoolean("is_multi_account", false).apply();
                    callback.onVerified(false);
                } else {
                    // MULTI-ACCOUNT DETECTED: Device is already registered to a different user!
                    Log.w(TAG, "Multi-account detected! Device " + deviceId + " is bound to " + boundUid + " but logged in as " + uid);
                    userRef.child("multiAccountFlag").setValue(true);
                    userRef.child("deviceId").setValue(deviceId);
                    prefs.edit().putBoolean("is_multi_account", true).apply();
                    callback.onVerified(true);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Device verification cancelled (permission denied or offline): " + error.getMessage());
                // Permissive fallback: do not block legitimate users if rules restrict /devices
                userRef.child("deviceId").setValue(deviceId);
                callback.onVerified(false);
            }
        });
    }

    public boolean isMultiAccountFlaggedLocally() {
        return prefs.getBoolean("is_multi_account", false);
    }
}

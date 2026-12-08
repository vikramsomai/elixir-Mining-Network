package network.lynx.app;

import androidx.annotation.NonNull;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Server-first read of a few named fields of users/{uid}.
 *
 * Reading users/{uid} itself downloads the whole record, including its ever-growing
 * ledger / transactions / commissions / notifications history. Background workers run
 * hourly on every device, so they must read only the fields they use.
 */
final class UserFields {

    private final Map<String, Object> values;
    private final boolean exists;

    private UserFields(Map<String, Object> values, boolean exists) {
        this.values = values;
        this.exists = exists;
    }

    /** Fetches each field with its own get(); fails if any read fails, like a single get(). */
    static Task<UserFields> fetch(@NonNull String uid, @NonNull String... fields) {
        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(uid);
        List<Task<DataSnapshot>> reads = new ArrayList<>();
        for (String f : fields) reads.add(userRef.child(f).get());
        return Tasks.whenAllSuccess(reads).continueWith(t -> {
            Map<String, Object> map = new HashMap<>();
            boolean any = false;
            List<Object> snaps = t.getResult();
            for (int i = 0; i < fields.length; i++) {
                Object v = ((DataSnapshot) snaps.get(i)).getValue();
                if (v != null) {
                    map.put(fields[i], v);
                    any = true;
                }
            }
            return new UserFields(map, any);
        });
    }

    /** True if at least one requested field exists. */
    boolean exists() { return exists; }

    boolean getBoolean(String field, boolean def) { return UserDataSanitizer.coerceBoolean(values.get(field), def); }

    long getLong(String field, long def) { return UserDataSanitizer.coerceLong(values.get(field), def); }

    double getDouble(String field, double def) { return UserDataSanitizer.coerceDouble(values.get(field), def); }

    String getString(String field) {
        Object v = values.get(field);
        return v instanceof String ? (String) v : null;
    }
}

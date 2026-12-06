package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;

import java.util.HashMap;
import java.util.Map;

public class UserActivityTracker {
    private static final String TAG = "UserActivityTracker";
    private final Context context;

    public UserActivityTracker(Context context) {
        this.context = context;

        // Update user's active status when app starts
        updateUserActiveStatus();
    }

    /**
     * Updates the user's active status and lastActive timestamp
     */
    public void updateUserActiveStatus() {
        UserRepository.getInstance().setLastActiveAt(System.currentTimeMillis());
    }

    /**
     * Static method to check and update activity status for all users
     * This is called by the ActivityCheckWorker
     */
    public static void checkAllUsersActivity() {
        UserRepository.getInstance().setLastActiveAt(System.currentTimeMillis());
    }
}
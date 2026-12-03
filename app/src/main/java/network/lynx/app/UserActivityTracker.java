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
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;

        String userId = user.getUid();
        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(userId);

        // Update lastActive timestamp
        userRef.child("lastActive").setValue(System.currentTimeMillis());

        // Set isActive to true
        userRef.child("isActive").setValue(true);

        Log.d(TAG, "Updated user active status for: " + userId);

        // Also update referrals' active status
//        ReferralCommissionManager.updateReferralsActiveStatus(userId);
    }

    /**
     * Static method to check and update activity status for all users
     * This is called by the ActivityCheckWorker
     */
    public static void checkAllUsersActivity() {
        Log.d(TAG, "Updating activity for current user");

        // Get current user
        FirebaseUser currentUser = FirebaseAuth.getInstance().getCurrentUser();
        if (currentUser == null) return;

        String currentUserId = currentUser.getUid();

        // Update current user's active status atomically
        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(currentUserId);
        Map<String, Object> updates = new HashMap<>();
        updates.put("lastActive", ServerValue.TIMESTAMP);
        updates.put("isActive", true);
        userRef.updateChildren(updates)
                .addOnSuccessListener(aVoid -> Log.d(TAG, "Current user activity updated successfully"))
                .addOnFailureListener(e -> Log.w(TAG, "Failed to update user activity", e));
    }
}
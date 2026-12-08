package network.lynx.app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class NotificationActivity extends AppCompatActivity implements NotificationAdapter.NotificationClickListener {
    private static final String TAG = "NotificationActivity";

    private ImageView btnBack;
    private TextView unreadCountBadge, btnMarkAllRead;
    private TextView chipFilterAll, chipFilterSquad, chipFilterMining, chipFilterRewards, chipFilterSystem;
    private RecyclerView notificationRecyclerView;
    private NotificationAdapter adapter;
    private SwipeRefreshLayout swipeRefresh;
    private LinearLayout emptyView;
    private TextView emptyTitle, emptyMessage;

    private DatabaseReference notificationsRef;
    private String userId;
    private final List<NotificationInfo> notificationList = new ArrayList<>();
    private String currentCategory = "all";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_notification);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, insets) -> {
            androidx.core.graphics.Insets sb = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
            return insets;
        });

        initializeViews();
        setupFilters();
        loadNotifications();
    }

    private void initializeViews() {
        btnBack = findViewById(R.id.btnBack);
        unreadCountBadge = findViewById(R.id.unreadCountBadge);
        btnMarkAllRead = findViewById(R.id.btnMarkAllRead);
        chipFilterAll = findViewById(R.id.chipFilterAll);
        chipFilterSquad = findViewById(R.id.chipFilterSquad);
        chipFilterMining = findViewById(R.id.chipFilterMining);
        chipFilterRewards = findViewById(R.id.chipFilterRewards);
        chipFilterSystem = findViewById(R.id.chipFilterSystem);
        swipeRefresh = findViewById(R.id.swipeRefresh);
        notificationRecyclerView = findViewById(R.id.notificationRecyclerView);
        emptyView = findViewById(R.id.emptyView);
        emptyTitle = findViewById(R.id.emptyTitle);
        emptyMessage = findViewById(R.id.emptyMessage);

        btnBack.setOnClickListener(v -> finish());

        notificationRecyclerView.setLayoutManager(new LinearLayoutManager(this));
        adapter = new NotificationAdapter(this);
        notificationRecyclerView.setAdapter(adapter);

        btnMarkAllRead.setOnClickListener(v -> markAllAsRead());

        swipeRefresh.setColorSchemeColors(ContextCompat.getColor(this, R.color.colorPrimary));
        swipeRefresh.setOnRefreshListener(this::loadNotifications);

        // Get Current User ID
        SharedPreferences prefs = getSharedPreferences("userData", Context.MODE_PRIVATE);
        userId = prefs.getString("userid", null);
        FirebaseUser currentUser = FirebaseAuth.getInstance().getCurrentUser();
        if ((userId == null || userId.isEmpty()) && currentUser != null) {
            userId = currentUser.getUid();
        }

        if (userId != null && !userId.isEmpty()) {
            notificationsRef = FirebaseDatabase.getInstance().getReference("users").child(userId).child("notifications");
        }
    }

    private void setupFilters() {
        TextView[] chips = {chipFilterAll, chipFilterSquad, chipFilterMining, chipFilterRewards, chipFilterSystem};
        String[] categories = {"all", "squad", "mining", "reward", "system"};

        for (int i = 0; i < chips.length; i++) {
            final int index = i;
            chips[i].setOnClickListener(v -> {
                currentCategory = categories[index];
                for (int j = 0; j < chips.length; j++) {
                    if (j == index) {
                        chips[j].setBackgroundResource(R.drawable.chip_background_active);
                        chips[j].setTextColor(ContextCompat.getColor(this, R.color.profitGreen));
                    } else {
                        chips[j].setBackgroundResource(R.drawable.chip_background_inactive);
                        chips[j].setTextColor(ContextCompat.getColor(this, R.color.textSecondary));
                    }
                }
                adapter.applyFilter(currentCategory);
                checkEmptyState();
            });
        }
    }

    private void loadNotifications() {
        if (notificationsRef == null) {
            notificationList.clear();
            adapter.setNotifications(notificationList);
            updateUnreadBadge();
            checkEmptyState();
            if (swipeRefresh != null) swipeRefresh.setRefreshing(false);
            return;
        }

        swipeRefresh.setRefreshing(true);
        notificationsRef.limitToLast(50).addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                swipeRefresh.setRefreshing(false);
                notificationList.clear();
                // Keep at most the 50 shown here; older ones are never visible anyway.
                HistoryTrimmer.capNotifications(userId, snapshot);

                if (snapshot.exists() && snapshot.hasChildren()) {
                    for (DataSnapshot child : snapshot.getChildren()) {
                        NotificationInfo info = child.getValue(NotificationInfo.class);
                        // Old app versions wrote "Tap to claim your 0.00 LYX" session notes;
                        // sessions are credited automatically now, so those are just noise.
                        if (info != null && info.getMessage() != null
                                && info.getMessage().contains("claim your 0.00 LYX")) {
                            continue;
                        }
                        if (info != null) {
                            if (info.getId() == null || info.getId().isEmpty()) {
                                info.setId(child.getKey());
                            }
                            // Auto map action if missing
                            if (info.getActionType() == null || info.getActionType().isEmpty()) {
                                if ("referral_ping".equals(info.getType())) {
                                    info.setActionType("open_mining");
                                    info.setActionLabel("Start Session");
                                }
                            }
                            notificationList.add(info);
                        }
                    }
                }

                // Real notifications only - no dummy data
                if (!notificationList.isEmpty()) {
                    Collections.sort(notificationList, (a, b) -> Long.compare(b.getTimestamp(), a.getTimestamp()));
                }
                adapter.setNotifications(notificationList);
                updateUnreadBadge();
                checkEmptyState();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                swipeRefresh.setRefreshing(false);
                Log.e(TAG, "Error loading notifications: " + error.getMessage());
                notificationList.clear();
                adapter.setNotifications(notificationList);
                updateUnreadBadge();
                checkEmptyState();
            }
        });
    }

    private void updateUnreadBadge() {
        int unread = adapter.getUnreadCount();
        if (unread > 0) {
            unreadCountBadge.setVisibility(View.VISIBLE);
            unreadCountBadge.setText(unread + " New");
        } else {
            unreadCountBadge.setVisibility(View.GONE);
        }

        // Sync with Firebase unread count
        if (userId != null && !userId.isEmpty()) {
            FirebaseDatabase.getInstance().getReference("users").child(userId)
                    .child("unreadNotifications").setValue(unread);
        }
    }

    private void checkEmptyState() {
        boolean isEmpty = adapter.getItemCount() == 0;
        emptyView.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        notificationRecyclerView.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
    }

    private void markAllAsRead() {
        adapter.markAllAsRead();
        updateUnreadBadge();

        if (notificationsRef != null) {
            notificationsRef.addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    if (snapshot.exists()) {
                        for (DataSnapshot child : snapshot.getChildren()) {
                            child.getRef().child("read").setValue(true);
                        }
                    }
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {}
            });
        }
        ToastUtils.showInfo(this, "All notifications marked as read");
    }

    @Override
    public void onItemClick(NotificationInfo notification) {
        updateUnreadBadge();
        if (notificationsRef != null && notification.getId() != null && !notification.getId().startsWith("init_")) {
            notificationsRef.child(notification.getId()).child("read").setValue(true);
        }
    }

    @Override
    public void onActionClick(NotificationInfo notification) {
        onItemClick(notification);
        String action = notification.getActionType();
        if (action == null) return;

        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);

        switch (action) {
            case "open_mining":
            case "mine":
                intent.putExtra("target_tab", R.id.navProfile);
                startActivity(intent);
                finish();
                break;

            case "open_referral":
            case "referral":
                intent.putExtra("target_tab", R.id.referral);
                startActivity(intent);
                finish();
                break;

            case "open_checkin":
            case "home":
                intent.putExtra("target_tab", R.id.navHome);
                startActivity(intent);
                finish();
                break;

            case "open_rewards":
            case "rewards":
                intent.putExtra("target_tab", R.id.navSquad);
                startActivity(intent);
                finish();
                break;

            case "open_blogs":
            case "news":
                startActivity(new Intent(this, NewsFeedActivity.class));
                finish();
                break;

            default:
                break;
        }
    }

    @Override
    public void onDeleteClick(NotificationInfo notification, int position) {
        if (notificationsRef != null && notification.getId() != null && !notification.getId().startsWith("init_")) {
            notificationsRef.child(notification.getId()).removeValue();
        }
        adapter.removeItem(position);
        updateUnreadBadge();
        checkEmptyState();
        ToastUtils.showInfo(this, "Notification dismissed");
    }
}

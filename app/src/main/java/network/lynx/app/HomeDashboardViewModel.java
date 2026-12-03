package network.lynx.app;

import androidx.annotation.NonNull;

import java.util.function.Consumer;

/**
 * Phase 5 extraction seam: holds Home dashboard UI state (Status Card balance,
 * 7-Day Streak Ladder day, Squad Boost expiry, verified flag) and owns the
 * RTDB user listener lifecycle so HomeFragment no longer manages it inline.
 *
 * This is a clean seam; callers bind a state consumer and unbind in
 * onDestroyView. All RTDB writes remain server-authoritative.
 */
public final class HomeDashboardViewModel {

    public static final class State {
        public double balance;
        public int streakDay;
        public boolean verified;
        public long boostExpiresAt;

        public boolean isBoostActive(long now) {
            return boostExpiresAt > now;
        }
    }

    private final UserRepository repository = UserRepository.getInstance();
    private final State state = new State();
    private UserRepository.UserDataListener listener;
    private Consumer<State> sink;

    /** Bind and start observing user data. */
    public void bind(@NonNull Consumer<State> stateSink) {
        this.sink = stateSink;
        if (listener == null) {
            listener = user -> {
                if (user == null) return;
                state.balance = user.balance;
                state.streakDay = user.streakCount;
                state.verified = user.emailVerified;
                state.boostExpiresAt = user.boostExpiresAt;
                if (sink != null) sink.accept(state);
            };
            repository.addUserDataListener(listener);
        }
    }

    /** Detach the listener (call in onDestroyView to avoid leaks). */
    public void unbind() {
        if (listener != null) {
            repository.removeUserDataListener(listener);
            listener = null;
        }
        sink = null;
    }

    @NonNull
    public State state() {
        return state;
    }
}
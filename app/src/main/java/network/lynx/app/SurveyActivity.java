package network.lynx.app;

import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.makeopinion.cpxresearchlib.CPXResearch;
import com.makeopinion.cpxresearchlib.CPXResearchListener;
import com.makeopinion.cpxresearchlib.models.CPXCardConfiguration;
import com.makeopinion.cpxresearchlib.models.TransactionItem;

import java.util.List;

/**
 * Dedicated full-screen CPX Research surveys page (Swiss-minimalist).
 * App ID 38124 + secure hash (BuildConfig.CPX_SECURITY_HASH from local.properties)
 * are configured in LynxApplication.
 */
public class SurveyActivity extends AppCompatActivity {

    private FrameLayout surveyContainer;
    private TextView surveyEmpty;
    private CPXResearchListener cpxListener;
    private boolean cardsInserted = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_surveys);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, insets) -> {
            androidx.core.graphics.Insets sb = insets.getInsets(WindowInsetsCompat.Type.statusBars());
            v.setPadding(v.getPaddingLeft(), sb.top, v.getPaddingRight(), v.getPaddingBottom());
            return insets;
        });

        surveyContainer = findViewById(R.id.surveyContainer);
        surveyEmpty = findViewById(R.id.surveyEmpty);
        findViewById(R.id.btnSurveysBack).setOnClickListener(v -> finish());
    }

    private CPXResearch getCpx() {
        if (getApplication() instanceof LynxApplication) {
            return ((LynxApplication) getApplication()).getCpxResearch();
        }
        return null;
    }

    @Override
    protected void onStart() {
        super.onStart();
        CPXResearch cpx = getCpx();
        if (cpx == null || surveyContainer == null) return;

        if (!cardsInserted) {
            try {
                CPXCardConfiguration cfg = new CPXCardConfiguration.Builder()
                        .accentColor(ContextCompat.getColor(this, R.color.colorPrimary))
                        .promotionAmountColor(ContextCompat.getColor(this, R.color.colorPrimary))
                        .starColor(ContextCompat.getColor(this, R.color.colorPrimary))
                        .cardsOnScreen(3)
                        .maximumSurveys(6)
                        .cornerRadius(8f)
                        .build();
                cpx.insertCPXResearchCardsIntoContainer(this, surveyContainer, cfg);
                cardsInserted = true;
            } catch (Exception ignored) {}
        }

        if (cpxListener == null) {
            cpxListener = new CPXResearchListener() {
                @Override public void onSurveysUpdated() { updateEmptyState(); }
                @Override public void onTransactionsUpdated(List<TransactionItem> unpaid) {}
                @Override public void onSurveysDidOpen() {}
                @Override public void onSurveysDidClose() { updateEmptyState(); }
                @Override public void onSurveyDidOpen() {}
                @Override public void onSurveyDidClose() { updateEmptyState(); }
            };
        }
        try { cpx.registerListener(cpxListener); } catch (Exception ignored) {}
        updateEmptyState();
    }

    @Override
    protected void onStop() {
        CPXResearch cpx = getCpx();
        if (cpx != null && cpxListener != null) {
            try { cpx.removeListener(cpxListener); } catch (Exception ignored) {}
        }
        super.onStop();
    }

    private void updateEmptyState() {
        CPXResearch cpx = getCpx();
        boolean empty = (cpx == null) || (cpx.getSurveys() == null) || cpx.getSurveys().isEmpty();
        if (surveyEmpty != null) surveyEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (surveyContainer != null) surveyContainer.setVisibility(empty ? View.GONE : View.VISIBLE);
    }
}
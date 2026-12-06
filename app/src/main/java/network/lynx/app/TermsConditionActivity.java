package network.lynx.app;

import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

public class TermsConditionActivity extends AppCompatActivity {

    ImageView back;
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            EdgeToEdge.enable(this);
        } catch (Throwable ignored) {}
        setContentView(R.layout.activity_terms_condition);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, insets) -> {
            Insets sb = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
            return insets;
        });
        android.widget.TextView legal = findViewById(R.id.legalText);
        legal.setText(androidx.core.text.HtmlCompat.fromHtml(
                LegalText.read(this, R.raw.legal_terms), androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY));
        legal.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
        back=findViewById(R.id.backNav);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                finish();
            }
        });
    }
}
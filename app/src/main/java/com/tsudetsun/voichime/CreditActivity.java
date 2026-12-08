package com.tsudetsun.voichime;

import android.graphics.Color;
import android.os.Bundle;
import android.text.method.LinkMovementMethod;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.text.HtmlCompat;

public class CreditActivity extends AppCompatActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_credit);

        TextView creditsText = findViewById(R.id.creditsText);
        creditsText.setText(HtmlCompat.fromHtml(getString(R.string.credits_html).trim(),
                HtmlCompat.FROM_HTML_MODE_LEGACY));
        creditsText.setMovementMethod(LinkMovementMethod.getInstance());
        creditsText.setLinkTextColor(Color.parseColor("#1E88E5"));

        findViewById(R.id.btnBackCredit).setOnClickListener(v -> finish());
    }
}

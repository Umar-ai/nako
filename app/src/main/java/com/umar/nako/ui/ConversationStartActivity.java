package com.umar.nako.ui;

import android.content.Intent;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.umar.nako.databinding.ActivityConversationStartBinding;

/** Explains the free conversation and starts it. No topic or difficulty selection by design. */
public class ConversationStartActivity extends AppCompatActivity {

    private ActivityConversationStartBinding binding;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        binding = ActivityConversationStartBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        // Keep content clear of the system bars.
        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        binding.toolbar.setNavigationOnClickListener(v -> finish());
        binding.buttonStart.setOnClickListener(v ->
                startActivity(new Intent(this, ConversationActivity.class)));
    }

    @Override
    protected void onStart() {
        super.onStart();
        binding.orb.start();
    }

    @Override
    protected void onStop() {
        binding.orb.stop();
        super.onStop();
    }
}

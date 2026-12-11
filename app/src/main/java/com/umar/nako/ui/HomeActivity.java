package com.umar.nako.ui;

import android.content.Intent;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.umar.nako.R;
import com.umar.nako.data.AuthRepository;
import com.umar.nako.databinding.ActivityHomeBinding;
import com.umar.nako.util.ThemeManager;

/** Placeholder home screen: shows the NAKO name, the light/dark toggle and a sign-out button. */
public class HomeActivity extends AppCompatActivity {

    private final AuthRepository authRepository = new AuthRepository();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        ActivityHomeBinding binding = ActivityHomeBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        // Keep content clear of the system bars.
        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        // Greet the signed-in user by username.
        String name = authRepository.getDisplayName();
        if (name != null) {
            binding.textWelcome.setText(getString(R.string.home_welcome, name));
            binding.textWelcome.setVisibility(android.view.View.VISIBLE);
        }

        // Set the initial state first, then attach the listener so it does not fire on setup.
        binding.switchDarkMode.setChecked(ThemeManager.isDarkActive(this));
        binding.switchDarkMode.setOnCheckedChangeListener(
                (button, isChecked) -> ThemeManager.setDarkEnabled(this, isChecked));

        binding.buttonStartConversation.setOnClickListener(v ->
                startActivity(new Intent(this, ConversationStartActivity.class)));

        binding.buttonSignOut.setOnClickListener(v -> {
            authRepository.signOut();
            Intent intent = new Intent(this, LoginActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(intent);
            finish();
        });
    }
}

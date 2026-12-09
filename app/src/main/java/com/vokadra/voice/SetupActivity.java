// SPDX-License-Identifier: GPL-3.0-or-later
package com.vokadra.voice;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class SetupActivity extends Activity {
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            setResult(RESULT_OK);
            finish();
            return;
        }
        var layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (24 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        var explanation = new TextView(this);
        explanation.setText("Разрешите Vokadra Voice использовать микрофон. Голос распознаётся на устройстве.");
        layout.addView(explanation);
        var allow = new Button(this);
        allow.setText("Разрешить микрофон");
        allow.setOnClickListener(view -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1));
        layout.addView(allow);
        setContentView(layout);
        if (saved == null) requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == 1 && grants.length == 1 && grants[0] == PackageManager.PERMISSION_GRANTED) {
            setResult(RESULT_OK);
            finish();
        }
    }
}

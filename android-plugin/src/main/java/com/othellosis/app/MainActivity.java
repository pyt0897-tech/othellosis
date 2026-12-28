package com.othellosis.app;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(OthellosisSenseiPlugin.class);
        super.onCreate(savedInstanceState);
    }
}

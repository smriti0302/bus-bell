package app.busbell;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(BusBellPlugin.class);
        super.onCreate(savedInstanceState);
    }
}

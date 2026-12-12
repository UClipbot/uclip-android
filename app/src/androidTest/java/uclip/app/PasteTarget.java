package uclip.app;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

/** A separate test APK with a real Android text field and system paste action. */
public class PasteTarget extends Activity {
    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        EditText field = new EditText(this);
        field.setContentDescription("粘贴目标");
        Button paste = new Button(this);
        paste.setText("粘贴系统剪贴板");
        paste.setOnClickListener(v -> field.onTextContextMenuItem(android.R.id.paste));
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.addView(field);
        layout.addView(paste);
        setContentView(layout);
        field.requestFocus();
    }
}

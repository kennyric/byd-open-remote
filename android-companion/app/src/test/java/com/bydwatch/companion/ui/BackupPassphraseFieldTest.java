package com.bydwatch.companion.ui;

import android.content.Context;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.ContextThemeWrapper;

import com.bydwatch.companion.R;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Guards the backup passphrase dialogs against the shipped regression where the field rendered
 * plaintext because the input type was applied before TextInputLayout attached the child.
 */
@RunWith(RobolectricTestRunner.class)
public class BackupPassphraseFieldTest {

    @Test
    public void passphraseFieldIsMaskedPasswordInputThatAllowsDeliberateReveal() {
        Context context = new ContextThemeWrapper(
                RuntimeEnvironment.getApplication(), R.style.Theme_BydWatch);
        TextInputLayout parent = new TextInputLayout(context);

        TextInputEditText edit = BackupActivity.newPassphraseEditText(context, parent);

        assertNotNull(edit);
        assertSame("helper must attach the edit to the supplied TextInputLayout",
                edit, parent.getEditText());
        assertTrue("passphrase must start masked",
                edit.getTransformationMethod() instanceof PasswordTransformationMethod);
        assertEquals("input type must be a text password variation",
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                edit.getInputType() & InputType.TYPE_MASK_VARIATION);
        assertTrue("passphrase field must be single line", edit.isSingleLine());
        assertEquals("the field needs the show/hide affordance",
                TextInputLayout.END_ICON_PASSWORD_TOGGLE, parent.getEndIconMode());
    }
}

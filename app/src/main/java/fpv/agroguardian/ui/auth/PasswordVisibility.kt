package fpv.agroguardian.ui.auth

import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.widget.EditText
import android.widget.TextView

/** "Mostrar / Ocultar" toggle for password fields that keeps the cursor where it was. */
object PasswordVisibility {
    fun toggle(field: EditText, control: TextView) {
        val cursor = field.selectionStart
        val visible = field.transformationMethod is PasswordTransformationMethod
        field.transformationMethod = if (visible) HideReturnsTransformationMethod.getInstance() else PasswordTransformationMethod.getInstance()
        control.text = if (visible) "Ocultar" else "Mostrar"
        field.setSelection(cursor.coerceIn(0, field.length()))
    }
}

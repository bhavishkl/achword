# AchWord

Android app for editing text inside floating text boxes (Word drawing shapes) in `.docx` files.

## Scope
- Open `.docx` files using Android's document picker.
- Detect DrawingML and legacy VML floating text boxes only.
- Edit text box contents in an editable list/dialog.
- Rewrite the same text boxes while retaining their shape geometry and surrounding OOXML.
- Export the edited `.docx` and invoke Android's print framework.

Ordinary paragraphs, tables, content controls, and placeholders are intentionally out of scope.

## Build
Open this project in Android Studio and sync Gradle. Requires JDK 17 and Android SDK 35.

## Important implementation note
DOCX is an OOXML ZIP package. AchWord edits only text nodes within `w:txbxContent` elements in XML package parts; it does not rebuild the document or convert it to PDF. Replacing text can still affect line wrapping if the replacement is longer than the original. Always review the exported file before printing.

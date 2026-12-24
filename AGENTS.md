# Mobile expense tracker design guide

Use this guide when generating or editing mobile screens for this repository. Start with the closest existing screen, reuse its layout, then change the content needed for the task.

## Pick a reference

The [individual screen gallery](design/screens/index.html) is the visual reference for standalone PNGs. The [six-screen collage](design/mobile-expenses.png) shows the overall dark Material direction. Use [the mobile requirements](Requirement.md) and [the SQLite design](database/README.md) to check field names, user actions and financial behavior.

| Task | Reference screen |
| --- | --- |
| Dashboard, totals or period controls | [My Expenses](design/screens/01-my-expenses.png) |
| Calendar or filters | [Date range](design/screens/02-date-range.png) and [Filter expenses](design/screens/05-filter-expenses.png) |
| Forms and multi-step entry | [Add expense](design/screens/10-add-expense.png) and [Confirm expense](design/screens/15-confirm-expense.png) |
| Records, line items or linked credits | [Expense details](design/screens/16-expense-details.png) |
| Account setup or balances | [Add credit card](design/screens/24-add-credit-card.png) and [Account details](design/screens/25-account-details.png) |

## Dark Material palette

| Role | Color | Use |
| --- | --- | --- |
| Background | `#141318` | Full screen and field label cutouts |
| Surface | `#211F26` | Activity rows and grouped records |
| Summary surface | `#332D40` | Prominent financial summary |
| Primary / on primary | `#D0BCFF` / `#271C38` | Filled action and its label |
| Selected container | `#494056` | Selected chip or navigation indicator |
| Primary / secondary text | `#E8E1EB` / `#CAC4D0` | Titles and values / labels and supporting text |
| Outline | `#938F99` | Text fields and calendar inputs |
| Credit / credit container | `#8CD9BA` / `#25443B` | Credit amount and reward icon background |

Use flat tonal surfaces and restrained outlined icons. Show selection with a checkmark or active indicator. Pair financial colors with a sign and a descriptive label that still reads clearly in grayscale.

## Layout and typography

Dimensions below are logical design units measured from the individual screens. Compose at **412 × 860** and export at **2× (824 × 1720 PNG)**. Let live app layouts adapt to device width, safe areas, scrolling and larger text.

- Use 20-unit side insets. Stack the status area, app bar, screen title, context line and content. Keep a primary action above the navigation or bottom safe area. Use the existing Home, Expenses, Analytics, Accounts and More order on screens with bottom navigation. Detail and edit screens use a back affordance.
- Match the gallery font stack, Helvetica Neue, Arial, sans-serif. Use 29 units for a screen title (25 for long titles), 38 for a key amount, 17 for section headings, 15–16 for values and 12–14 for supporting text. Align amounts to the right in ledger rows.
- Reuse outlined fields with floating labels and 6-unit corners. Paired fields use two 180-unit columns with a 12-unit gap. Summary cards use 18-unit corners, list rows use 10, and the primary button is 48 units tall with a 24-unit radius.
- For longer content, let the body scroll in the app and show a representative viewport in the PNG. Keep the type readable and leave space for the bottom action.

## Keep the example ledger consistent

- My Expenses shows **From** and **To** above net spending. Use the same inclusive reporting range in filters, totals and activity. The reference period is 01–31 Oct 2026.
- Use the reference purchase when the same activity appears on several screens. On 22 Oct, a ₹799 mouse and ₹599 keyboard total ₹1,398 paid. A linked ₹5 cashback credit yields ₹1,393 net spent. Activity shows the receipt as +₹5. A spending breakdown shows its effect as −₹5.
- Keep **Account** and **Paid via** separate. Label a credit card balance **Amount owed**. Card setup accepts the last four digits and has separate statement and due days. Item type (Physical) and catalog category (Electronics) are also distinct.
- When using another scenario, label its period and currency. Check the numbers on all related screens against the same postings.

## Generate, edit and verify

1. Open the nearest reference PNG at full size. For image generation, supply that PNG as the reference and specify the exact field labels, dates, amounts, selected states and requested change.
2. For an edit, keep the existing numbered filename so links continue to work. For a new standalone screen, use the next available number and a descriptive lowercase slug, such as `NN-screen-name.png`. Export one complete screen per PNG.
3. Inspect the export for readable currency symbols, correct totals, consistent typography, clipped labels and overlap with bottom actions. Compare it side by side with its reference.
4. Update the gallery when its entries change. Rebuild [the downloadable bundle](design/mobile-screens.zip) from the current individual PNGs and index after a screen change. Check every gallery link and verify that the ZIP contains the same files.

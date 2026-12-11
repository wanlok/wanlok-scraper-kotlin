# Project rules

## Never convert old data

When the format of a task (or of a task template) changes, never write conversion rules for the old format: no migration code, no reading of the old form next to the new one, and no fallback value for a field that saved data doesn't have.

The user decides each time what happens to existing data: remove the tasks, or change them one by one by hand. Before making such a change, say which saved data it breaks and ask which of the two they want.

**Why:** the user wants the code to know only the current format.

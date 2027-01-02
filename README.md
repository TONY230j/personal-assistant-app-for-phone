# Day Assistant (v1.1.4)
Free, private assistant for one Android phone. Reads Gmail (read only), new WhatsApp notifications and the phone calendar, finds work, plans the day, reminds.

    Gmail (IMAP) + WhatsApp notifications + open WhatsApp chat -> free AI on the phone -> fixed safety rules
                                                         |-- dangerous --> "Be careful", never a task
                                                         |-- not sure  --> "Is this work for you?" yes / no
                                                         |-- task      --> day plan + 7:30 am brief + 6:30 pm check
    One-line summary -> numbers checked against the message -> Messages and "Summarise my mails"
    Space (Job, Freelancing, Content, Personal) = your correction > your memory > AI -> picker shows one space at a time
    Your corrections -> remembered per sender -> used next time

## Checklist
| # | Item | Status |
|---|---|---|
| 1 | Free AI tested on 67 invented messages and 22 invented chats | Done (Verified) |
| 2 | Safety rules, dates, planner, database, screens, mail reading | Done (Verified by 85 automated tests) |
| 3 | On the real phone | Gmail login, mail reading and sorting confirmed by screenshot (v0.9). Speed, calendar, reminders, voice: Needs Verification |
| 4 | Checked against about 50 real mails | In Progress: adverts and wrong dates found and fixed in v0.9.1 and v0.9.2, not yet confirmed |
| 5 | WhatsApp notifications and open-chat reading | Working on the real phone. Android turns chat reading off after an app update |
| 6 | Voice input, memory, commands, phone control, themes | Built; Needs Verification on the phone |
| 7 | Job space, and a space picker that keeps Today, Talk, Memory, Tasks and Messages separate | Built (v0.7); Needs Verification on the phone |
| 8 | One-line summary of each new message, and "Summarise my mails" | Built (v0.7); Needs Verification on real mails |
| 9 | Research with links: Wikipedia, MedlinePlus, Europe PMC, BBC News, and any page shared from the browser | Built (v0.8); 8 real questions tried here: weak on Indian tax and law. Needs Verification on the phone |
| 10 | Telugu/Hindi voice and commands, written in English letters | Built (v0.8); tested with typed text only. Needs Verification with real speech |
| 11 | Plan for today, tomorrow and the week; learns how long tasks take per space after 3 answers | Built (v0.9); Needs Verification on the phone |
| 12 | Clients, invoices, content calendar | Built (v0.9); Needs Verification on the phone |
| 12b | Locked backup, restore, undo, daily copy | Built (v1.0), automated tests pass; Needs Verification on the phone |
| 12e | Undo for No, Yes and Done; Recently closed list; select several tasks or questions | Built (v1.0.1), automated tests pass; Needs Verification on the phone |
| 12c | Regular jobs, hand-over to other AI apps | Pending |
| 12d | See your work on other devices, through your own GitHub account (v1.1.3) | Built; tested against a pretend GitHub and in a browser. Needs Verification with a real GitHub key and phone |
| 12f | Add and finish tasks from other devices (v1.2) | Pending |
| 13 | Rule 11 tracking: Google Sheet and Google Doc | Done (kept privately, not in this repository) |

## Undo and selecting
```text
Tap No / Yes / Done -> Undo bar stays until you act -> missed it? Tasks > Recently closed (30 days) > Bring back
Question -> Yes | No | Later -> Tasks > To decide (never closed by the app) -> Go ahead | No | Delete -> Undo
Select -> tick several -> Mark done | Not needed | Move -> one Undo for all; or Copy
Press and hold text (open message, task title, chat answer, memory) -> normal text selection -> Copy
```
Bringing back a question also takes back its "No". Undoing a "Yes" also takes back the trust in that sender.

## Plan, money and content
```text
Tasks + calendar + your times -> Today | Tomorrow | Week -> no room? shown, never dropped
"Invoice Ravi 5000 for logo, due Friday" -> fixed rules, no AI -> unclear amount or date? asks, saves nothing
      -> Unpaid -> overdue: Today screen and brief -> only you mark it Paid
"Plan a reel about X on Friday" -> Idea > Making > Ready > Posted
```
Money is stored in paise. Invoice numbers are never reused. Clients and invoices belong to Freelancing, posts to Content.

## Backup

```text
SAVE     all data -> locked with the recovery code (AES-256-GCM) -> place you choose -> read back and checked -> "Saved"
AUTO     once a day -> folder you choose -> keeps the last 7 of its own files
RESTORE  file + code -> wrong/damaged/newer: stops, nothing changes -> shows contents -> you confirm
         -> safety copy -> replace all or nothing -> reminders set again -> "Undo restore"
```

Not inside: Gmail password, AI file. A lost recovery code cannot be replaced. The copy for "Undo restore" stays unlocked in the app's private storage.

## Other devices
```text
Main phone -> compresses and locks a copy for each device with that device's own code (AES-256-GCM) -> one hidden GitHub gist per device
Other device -> docs/ page (GitHub Pages) -> address gives the gist, code gives the key -> opens the copy in the browser, also offline
Remove -> the gist and its old versions are deleted -> the device deletes its saved copy the next time it is online
```
Shared: tasks, plan with calendar events, clients, invoices, content, memory. Never shared: mails, chats, passwords.
The phone holds a GitHub key that can only touch gists; the app refuses a key that can do more. Other devices hold no key and are viewing only.
A hidden gist can be read by anyone who has its address, so the lock protects it. GitHub can see when a copy changes, not what is in it.
Page: repository Settings > Pages > Deploy from a branch > `main`, `/docs`. On a free GitHub account this needs a public repository.
Page test: `node tools/page-test.js` (see its first line).

## Research
```text
"Research X" -> sources (no key) -> passages that fit -> AI writes lines with [source] -> code check -> answer + links
                                      | none fit -> "I found nothing reliable" + browser search
```
The check drops a line if its source does not hold its numbers and most of its words. It cannot catch every wrong meaning.
Try real questions: copy `docs/live-questions.txt` to `docs/live`, run the tests, then `docs/eval_research.py`.

## WhatsApp chat reading
`ScreenReader.kt` uses Android Accessibility, limited to WhatsApp in `res/xml/screen_reader.xml`: it can look, not tap or type.
The idea (screen reading through Accessibility, hiding codes and card numbers) comes from Open Ultron, https://github.com/codeWithNitish01/OpenUltron (Apache-2.0). No code was copied.
WhatsApp's part names (`message_text`, `date`, `status`...) are NOT yet verified on a real phone; Setup shows a report button if they differ.

## Commands and phone control
```text
You type or speak -> Commands.kt (plain rules) -> open app / search / alarm / timer / reminder / pending list
                          | "open X and do Y"
                          v
   Control.kt reads the screen -> Guide.kt rule fits? -yes-> step
                          ^              | no -> AI picks from the visible list (checked in code)
                          |              v
                          +-- next <- risky? -> asks you first
```
Stops: bank/payment/password apps, password fields, 20 steps, 3 minutes, same screen twice, or your Stop button.
Navigation on invented screens (single steps): 15 of 16, 9 of 12, 10 of 10. Status on a real phone: Needs Verification.

Task lists ("Give all tasks and list completed and pending") are always read from the saved tasks by `Commands.tasks`, never written by the AI.

## Voice and memory
```text
Speak or type (bar on every screen, long-press icon, pull-down tile) -> Commands.kt
   command -> done at once, no AI | "Remember..." / "my X is Y" -> fact table | question -> Memory.kt picks saved lines -> AI -> number check -> answer
```
Only the user's own words are saved as memory. Passwords and card numbers are refused. "Ravi is my client" also sorts Ravi's messages.
The AI answered 16 of 16 invented questions correctly. Voice on a real phone: Needs Verification.

## Known limits
- New unseen chats: 9 of 10 correct after the rules (test chats2, item 409 is the known mistake).
- Task wording can be wrong; the original mail is always one tap away.
- Reads the first 2,500 characters of a mail, and no attachments. The first update covers the last 3 days, inbox only.
- Telugu/Hindi clock times ("6 baje") are shown as words, not used as an exact time.
- Messages that mention no clear action can be missed.

## Build and test
`gradle assembleDebug testDebugUnitTest` (Android SDK 36, JDK 21). AI check: `python docs/eval_model.py model.litertlm samples`.
The signing key is NOT in this repository, on purpose. Keep it private and copy it to `~/.android/debug.keystore` before building, or the new APK cannot be installed over the old app.
Set `DAY_MODEL` to a downloaded model file to also compare the real download with it.

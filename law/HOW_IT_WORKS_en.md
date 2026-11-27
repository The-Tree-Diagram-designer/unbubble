# How Unbubble decides

> A guide for Unbubble users. We are still in an early test version; this describes how this version works.

## The short version

While you scroll posts and news on your phone, Unbubble looks at the text on your screen. When a sentence **claims more than it shows**, and the stakes are high (acting on it could hurt your health or safety, cost you money, or affect your rights), it marks that sentence and says what the post is missing.

It doesn't decide whether the sentence is true, and it doesn't look anything up for you. It never takes sides: it doesn't care which side you or the author are on, and it uses the same yardstick no matter who posted.

## How it gets a result

1. Small models on your phone first pick out a few basic facts about the sentence: is the author stating it as fact, what is it about, and what evidence does the post give?
2. A fixed, public rulebook (called the "law code" during development, hence the folder name `law/`) then works out the result from those facts.

You get a nudge only when **all** of these are true:

- The author states it as fact, not as an opinion.
- The stakes are level 4 or 5 (see below).
- The post shows no real evidence for it.
- The text is complete and makes sense on its own.

When it isn't sure, it usually stays quiet. The exception is a few personal-safety claims. In a post, only the sentence that has the problem gets marked.

## What it leaves alone

- **Opinions**: likes and dislikes, judgments, positions and predictions, however strongly worded. Factual claims tucked inside an opinion still count.
- **Jokes, satire and plain questions.**
- **Fiction and literature**: reading and literature apps (e-books, novels, web fiction, comics, poetry) and literature websites are never read. In other apps, text that looks like a novel or a poem is skipped too.
- **The author's own experiences**: telling what happened to you is fine. Evidence matters only when the post jumps from "this happened to me" to "it's like this for everyone," or tells others to do the same.
- **Low-stakes claims**: everyday things, ordinary shopping, general discussion.
- **People**: it looks at whether a sentence lacks evidence. It doesn't rate the person who posted, and it never gives a source extra or less credit because of which outlet or organization it is.

## How high are the stakes?

Stakes mean: if you believed this sentence and it turned out to be wrong, how much would it matter? All examples below are made up. The app doesn't show numbers, just a short "Relates to..." line.

| Level | What it covers | Made-up example |
|---|---|---|
| 0 | Says nothing in particular | "Good morning, have a great weekend!" |
| 1 | Everyday experiences, small stuff | "The subway was more crowded than usual today." |
| 2 | Ordinary shopping and how-to info | "The noodle place on Riverbend Road has the cheapest beef noodles in town." |
| 3 | General health facts, everyday debate, predictions | "People who walk 10,000 steps a day sleep better." |
| 4 | Money, legal rights, elections, how groups see each other, war and violence, health habits | "Move all your savings into StarRiver Fund: 20% a year, guaranteed, no risk." "If your boss owes you wages, you lose the right to claim them after 30 days." |
| 5 | Personal safety: starting or stopping medicine, vaccines, drugs, first aid and escape, dangerous DIY, saying something isn't dangerous | "I quit my blood pressure pills and drink Greenwood tea every day. My blood pressure came down on its own." |

Level 5 covers only the side that could get you hurt if you act on it. Advice to see a doctor or take medicine as prescribed isn't level 5.

**Levels 0 to 3 never get a nudge. Only levels 4 and 5 do.** In Nudge settings you can choose:

- **Pop up all nudges** (recommended, the default): level 4 and level 5 nudges pop up at the top of the screen, with no sound or vibration.
- **Pop up only personal-safety nudges**: only level 5 pops up; the rest are kept in your nudge history.
- **Quiet: daily digest only**: nothing pops up. Nudges go into the daily digest (at most one a day, none on days with nothing), and you can see them anytime in your history.

The "Relates to..." lines you may see:

- Level 5: Relates to medication safety; Relates to whether to get medical care or take medicine; Relates to what to do in an emergency (first aid or escape); Relates to the safety of do-it-yourself work on electricity, gas and the like; Relates to whether precautions are still needed; Relates to personal safety.
- Level 4: Relates to decisions about investing or lending money; Relates to rights, rules, elections or public officials; Relates to how groups see each other, or to war and violence; Relates to an accusation against a government; Relates to a public accusation against a private person; Relates to health habits and check-ups; Relates to panic buying, evacuating, or acting against a group of people.

## What "missing" means

A nudge has just two parts: the "Relates to..." line, plus one plain line saying what the post is missing. It doesn't ask you questions and doesn't tell you what to do.

What counts as evidence: a specific study you could find, official statistics with a named source, original documents and records. A detailed first-hand account counts as proof that "this happened to me." Who said something is not evidence by itself, whether it's an ordinary person or an official.

The line you may see:

- "The post doesn't say where this comes from." No source at all. Health claims add "No study or medical guideline is mentioned"; how-to claims say "The post doesn't say where this method comes from."
- "This goes from some people's experiences to a whole group." (or "...to everyone") A few people's stories are treated as true for all.
- "The evidence in the post covers less than this sentence claims." For example, results from a few dozen people, or from animals, are presented as true for everyone.
- "The only basis is an unnamed source or hearsay." Think "I heard..." or "an insider says..."
- "It rests on someone's word. No document, data or record is shown."
- "The post says the evidence is in a video, image or link that isn't shown here."
- "The post shows nothing supporting this sentence." Usually for a claim mentioned in passing.
- "It rests on a media report. The original material isn't shown."
- "It says 'studies show' but doesn't name a study."
- "The evidence is the claimant's own figures, or research they paid for." For example, a seller using its own numbers to praise its own product.
- "It cites only the author's own earlier posts."
- "It reports a specific event without saying where the news came from."
- "It passes along a claim without saying where it started."
- "The source given only shows that someone wrote or said this." For example, the only source is a collection of home remedies.

Missing evidence doesn't mean the claim is wrong. A claim with no evidence can be right, and a claim with evidence can be wrong.

## "You could look this up"

Some sentences point to something you can check, like a report, a rule or a public record, but the post doesn't include the original. You don't get a nudge for these. It puts them under "To check" with the title "You could look this up." A health article that ends with just a hospital's name, and no specific study or document, usually lands here too. The exception is the most serious level, physical safety (level 5, like stopping a medicine or a first-aid step): there, an institution's name alone isn't enough, and you still get a nudge.

- This isn't a nudge. It doesn't say anything is wrong with the sentence, and the app doesn't look it up for you.
- The note is a plain statement, for example: "This sentence cites the Riverbend Water Quality Report. The post doesn't include the original. You can search for it."
- Tap "Look it up" to open a search in your own browser. You can edit the search terms first, and you pick the search engine. The app itself doesn't go online; your browser sends the search terms to your search engine, as with any search.
- Items under "To check" don't pop up. They go into the daily digest.

## Scam alerts and "Check before paying"

**Scam alerts**: when a post uses clear scam tactics, you see a separate "Possible scam warning." Your pop-up choice in Nudge settings doesn't affect it. For example, a post that:

- asks you to send money, a verification code or a password, while promising a reward or rushing you;
- threatens to freeze your account and asks you to click a link and enter a password or code;
- pretends to be an official agency and asks you to keep it secret, share your screen or move money to a "safe account";
- asks you to click a link or sign up while guaranteeing results, like "100% cure rate" or "guaranteed pass."

**Check before paying**: a post asks you to pay, sign up, donate or get in touch, and names a seller, platform or organization, or leaves only a phone number or account, but shows no clear scam tactic. The app then adds "Before you pay or sign up, check first" under "To check." It doesn't call it a scam or say whether it's legitimate. It just says you can check on an official website, official app or public page that you find yourself. If the post leaves only a phone number or account, it adds "Don't send money privately." In the saved sentence, the number shows as "[number hidden]."

Both are preliminary results, not a fact-check.

## It makes mistakes

- This is an early, experimental version. It will miss some things it should flag, and flag some things it shouldn't.
- Every result is preliminary, not a fact-check. It looks at what evidence the post shows, not at whether the claim is true.
- No nudge doesn't mean a post is fine, or that it was checked.
- If a nudge looks wrong, tap "Not right." The nudge is hidden and that sentence won't be flagged again. The mark is kept only on this phone, and nothing is sent anywhere.

## Privacy

- Everything happens on your phone. The app has no internet permission, and we have no server and no accounts, so we receive nothing.
- You choose which apps it reads; apps you leave unchecked aren't read. Banking, payment, crypto, password manager and authenticator apps, and system settings, are never read. Messaging, text and email apps are read only if you confirm each one. It never reads what you type or password fields.
- For images or videos with little text, it may take a screenshot of that app's window. With "Read video text" on (experimental, off by default), it screenshots the video area while a video plays and reads the subtitles and on-screen text. The text is read on your phone and the screenshot is thrown away right after; screenshots are never saved. It stops when the video is paused, you leave the video, or the screen locks. Audio is not used.
- Removing sensitive details is best effort. It can't be guaranteed.
- The sentence that got a nudge is saved in your nudge history, with the app, time and reason. It stays on this phone only: it's not uploaded and not backed up. You can delete one item or everything, and uninstalling the app deletes it all.
- Nudge notifications show the sentence itself. On the lock screen they only show how many nudges you have. Your phone's notification history, apps that can read notifications, or a watch may also see the sentence.

---

The full rulebook is public in our project repository, for anyone who wants the details.

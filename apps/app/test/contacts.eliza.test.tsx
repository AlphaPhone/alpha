// @vitest-environment happy-dom
import type { DeviceOperation } from "@elizaos/agent";
import { expect, it } from "vitest";
import { Machine as Contacts } from "../gen/app__contacts.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { button, fill, input, later, press, until } from "./alpha.tsx";
import { askOnPhone, bareHome, elizaOwner, finishTurn, onScreen, raiseConversation } from "./eliza/conversation.ts";

const owner = elizaOwner("contacts");

it('Shows a Contacts search only after approval (spec/app/contacts/index.md, "Filtering or changing the filter chip starts a new list"; spec/app/contacts/agent.md, "The agent reads only the conversation, voicemail or contact open on screen, as the phone last read it")', async () => {
  const mine = owner();
  const { alpha, runtime, world, journal, send } = await askOnPhone(mine);
  world.telephony.people.push({
    id: "42", displayName: "Shaw Walters", givenName: "Shaw", familyName: "Walters",
    phoneNumbers: [{ number: "+14155550101", type: "mobile" }], emailAddresses: [], revision: 1,
  });
  const people = structuredClone(world.telephony.people);
  const ask = async (query: string) => {
    const prompt = `Find ${query} in my contacts`;
    const operation = { type: "contact_show", query } satisfies DeviceOperation;
    await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation } }, prompt);
    await mine.script({ kind: "text", parts: ["[answer] Review the contact search on your phone."] }, prompt);
    const turn = await send(prompt);
    await onScreen(() => {
      expect(button("Approve")?.disabled).toBe(false);
      expect(document.body.textContent).toContain(`Show contacts matching “${query}”.`);
    });
    return { turn, operation };
  };

  await raiseConversation(alpha, runtime);
  await ask("Maya");
  await press("Decline");
  await onScreen(() => expect(button("Approve")).toBeUndefined());
  await until(alpha, alpha.runtime, Shell, (state) => state.trail.length === 0);
  expect(journal.size).toBe(0);

  const { turn, operation } = await ask("Walters");
  expect(button("Clear filter Walters")).toBeUndefined();
  await press("Approve");
  await until(alpha, alpha.runtime, Contacts, (state) => state.front && state.sought && state.list.status === "Loaded" && state.rows === 1);
  await finishTurn(alpha, runtime, turn);
  await onScreen(() => {
    expect([button("Clear filter Walters"), button("Shaw Walters")].every(Boolean)).toBe(true);
    expect(button("Maya Chen")).toBeUndefined();
    const receipt = [...journal.values()].find((entry) => entry.operation === JSON.stringify(operation));
    expect([receipt?.acknowledged, receipt?.evidence.result]).toEqual([true, { kind: "contact-show", status: "shown" }]);
  });
  expect([world.telephony.people, world.telephony.placed, world.telephony.sent]).toEqual([people, [], []]);
});

it('Create, change and delete the contacts named in Ask Alpha (spec/app/contacts/index.md, "A new contact the agent proposed opens the form holding what the owner gave"; spec/app/contacts/agent.md, "Nothing is done but what the owner approved, as it was shown, once"; spec/app/contacts/agent.md, "Only the phone answers the action, and the request ends as that answer says")', async () => {
  const mine = owner();
  const { alpha, runtime, world, journal, send } = await askOnPhone(mine);
  const nameOnly = "Test User";
  const nameAndNumber = "Another Test User";
  const oldNumber = "4155550189";
  const savedNumber = "4155550190";
  const replacementNumber = "4155550191";
  const draftNumber = "4159611510";
  const originalEmail = "shaw@example.test";
  const appendedEmail = "shaw.work@example.test";
  const people = () => world.telephony.people;
  people().push({
    id: "42", displayName: "Shaw Walters", givenName: "Shaw", familyName: "Walters", phoneNumbers: [],
    emailAddresses: [{ address: originalEmail, type: "work" }], revision: 1,
  });
  const shaw = () => people().find(({ id }) => id === "42");
  const testUser = () => people().find(({ displayName }) => displayName === nameOnly);
  const seenReceipts = new Set<string>();
  const unseenReceipt = (operation: DeviceOperation) => [...journal.entries()]
    .findLast(([id, entry]) => !seenReceipts.has(id) && entry.operation === JSON.stringify(operation));
  const receiptFor = (operation: DeviceOperation) => unseenReceipt(operation)?.[1];
  const hasReceipt = async (operation: DeviceOperation, result: unknown) => {
    let matchedId: string | undefined;
    await onScreen(() => {
      const matched = unseenReceipt(operation);
      expect(matched?.[1]).toMatchObject({ acknowledged: true, evidence: { result } });
      matchedId = matched?.[0];
    });
    if (matchedId !== undefined) seenReceipts.add(matchedId);
  };
  const say = async (prompt: string, operation: DeviceOperation) => {
    await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation } }, prompt);
    await mine.script({ kind: "text", parts: ["[answer] Check the contact on your phone."] }, prompt);
    return send(prompt);
  };
  const startReview = async (operation: DeviceOperation) => {
    await onScreen(() => expect(button("Approve")?.disabled).toBe(false));
    expect(receiptFor(operation)).toBeUndefined();
    await press("Approve");
    await onScreen(() => {
      expect(document.querySelector('[role="region"][data-alpha-review]')).not.toBeNull();
      expect(receiptFor(operation)?.acknowledged).toBe(false);
    });
  };
  const goHome = () => bareHome(alpha);

  const formShows = () => [input("First name")?.value, input("Last name")?.value, document.querySelector<HTMLInputElement>('input[type="tel"]')?.value];
  const editNewContact = async () => {
    await onScreen(() => expect(document.querySelector("[data-alpha-contact-create]")).not.toBeNull());
    await press("Edit");
  };
  await raiseConversation(alpha, runtime);
  const unsaved = { type: "contact_create", contact: { displayName: nameOnly } } satisfies DeviceOperation;
  const unsavedTurn = await say("Add a contact named Test User", unsaved);
  await editNewContact();
  await until(alpha, alpha.runtime, Contacts, (state) => state.front && state.form === "Proposed" && state.sheet.names === 1 && state.sheet.phones === 0);
  await hasReceipt(unsaved, { kind: "contact-draft", status: "opened" });
  await finishTurn(alpha, runtime, unsavedTurn);
  await goHome();
  await raiseConversation(alpha, runtime);
  const numbered = { type: "contact_create", contact: { displayName: nameOnly, phoneNumbers: [draftNumber] } } satisfies DeviceOperation;
  const numberedTurn = await say(`Create a new contact for Test User with phone number ${draftNumber}`, numbered);
  await editNewContact();
  await until(alpha, alpha.runtime, Contacts, (state) => state.front && state.form === "Proposed" && state.sheet.names === 1 && state.sheet.phones === 1);
  await hasReceipt(numbered, { kind: "contact-draft", status: "opened" });
  await finishTurn(alpha, runtime, numberedTurn);
  expect(formShows()).toEqual(["Test", "User", draftNumber]);
  await fill("Last name", "Userson");
  await until(alpha, alpha.runtime, Contacts, (state) => state.form === "Adding" && state.sheet.phones === 1);
  await goHome();
  await raiseConversation(alpha, runtime);
  const held = { type: "contact_create", contact: { phoneNumbers: [oldNumber] } } satisfies DeviceOperation;
  const heldTurn = await say(`Add a contact for ${oldNumber}`, held);
  await editNewContact();
  await hasReceipt(held, { kind: "contact-draft", status: "draft-open" });
  await finishTurn(alpha, runtime, heldTurn);
  expect(formShows()).toEqual(["Test", "Userson", draftNumber]);
  expect(people().some(({ displayName }) => displayName === nameOnly)).toBe(false);
  await press("Cancel");
  await until(alpha, alpha.runtime, Contacts, (state) => state.front && state.form === "Shut");
  await goHome();

  const drafts = [
    { prompt: "Create a new contact named Test User", contact: { displayName: nameOnly }, names: 1, phones: 0, mode: "save" as const },
    { prompt: `Create a new contact for ${nameAndNumber} with phone number ${savedNumber}`, contact: { displayName: nameAndNumber, phoneNumbers: [savedNumber] }, names: 1, phones: 1, mode: "edit" as const },
    { prompt: `Create a new contact for ${replacementNumber}`, contact: { phoneNumbers: [replacementNumber] }, names: 0, phones: 1, mode: "save" as const },
  ];
  for (const { prompt, contact, names, phones, mode } of drafts) {
    await raiseConversation(alpha, runtime);
    const before = new Set(people().map(({ id }) => id));
    const operation = { type: "contact_create", contact } satisfies DeviceOperation;
    const turn = await say(prompt, operation);
    await onScreen(() => expect(document.querySelector("[data-alpha-contact-create]")).not.toBeNull());
    expect(people().map(({ id }) => id)).toEqual([...before]);
    if (mode === "edit") {
      await press("Edit");
      await until(alpha, alpha.runtime, Contacts, (state) => state.front && state.form === "Proposed" && state.sheet.names === names && state.sheet.phones === phones);
      await hasReceipt(operation, { kind: "contact-draft", status: "opened" });
      await finishTurn(alpha, runtime, turn);
      expect(people().map(({ id }) => id)).toEqual([...before]);
      await onScreen(() => expect(button("Save")?.disabled).toBe(false));
      await press("Save");
      await until(alpha, alpha.runtime, Contacts, (state) => state.front && state.form === "Shut");
    } else {
      await onScreen(() => expect(button("Save")?.disabled).toBe(false));
      await press("Save");
      await hasReceipt(operation, { kind: "contact-draft", status: "opened" });
      await finishTurn(alpha, runtime, turn);
    }
    expect(people().filter(({ id }) => !before.has(id))).toEqual([
      expect.objectContaining({
        ...(contact.displayName === undefined ? { givenName: "", familyName: "" } : { displayName: contact.displayName }),
        phoneNumbers: (contact.phoneNumbers ?? []).map((number) => ({ number, type: "mobile" })),
        emailAddresses: [],
      }),
    ]);
    await goHome();
  }

  await raiseConversation(alpha, runtime);
  const existing = testUser();
  if (existing === undefined) throw new Error("The name-only contact was not saved");
  existing.phoneNumbers = [{ number: oldNumber, type: "work" }];
  existing.revision += 1;
  const change = { type: "contact_update", query: nameOnly, set: { phoneNumbers: [replacementNumber] } } satisfies DeviceOperation;
  const changeTurn = await say(`Change the contact Test User to have the phone number ${replacementNumber}`, change);
  await startReview(change);
  await onScreen(() => expect(button("Change Test User")?.disabled).toBe(false));
  expect(button("Save changes to Test User")).toBeUndefined();
  await press("Change Test User");
  await onScreen(() => expect(button("Save changes to Test User")?.disabled).toBe(false));
  expect(testUser()?.phoneNumbers).toEqual([{ number: oldNumber, type: "work" }]);
  existing.emailAddresses = [{ address: "address-added-outside@example.test", type: "work" }];
  existing.revision += 1;
  await press("Save changes to Test User");
  await onScreen(() => expect(button("Show again")?.disabled).toBe(false));
  expect(receiptFor(change)?.acknowledged).toBe(false);
  expect(testUser()?.phoneNumbers).toEqual([{ number: oldNumber, type: "work" }]);
  await press("Show again");
  await onScreen(() => expect(button("Save changes to Test User")?.disabled).toBe(false));
  expect(document.querySelector("[data-alpha-review]")?.textContent).toContain("address-added-outside@example.test");
  await press("Save changes to Test User");
  await hasReceipt(change, { kind: "contact-write", status: "saved" });
  await finishTurn(alpha, runtime, changeTurn);
  expect(testUser()).toMatchObject({
    phoneNumbers: [{ number: replacementNumber, type: "mobile" }],
    emailAddresses: [{ address: "address-added-outside@example.test", type: "work" }],
  });

  const edit = { type: "contact_update", query: "Shaw Walters", add: { emailAddresses: [appendedEmail] } } satisfies DeviceOperation;
  const editTurn = await say(`Edit the Shaw Walters contact, add the email ${appendedEmail}`, edit);
  await startReview(edit);
  await onScreen(() => expect(button("Save changes to Shaw Walters")?.disabled).toBe(false));
  expect(shaw()?.emailAddresses).toEqual([{ address: originalEmail, type: "work" }]);
  await press("Save changes to Shaw Walters");
  await hasReceipt(edit, { kind: "contact-write", status: "saved" });
  await finishTurn(alpha, runtime, editTurn);
  expect(shaw()?.emailAddresses).toEqual([{ address: originalEmail, type: "work" }, { address: appendedEmail, type: "home" }]);

  const remove = { type: "contact_delete", query: nameOnly } satisfies DeviceOperation;
  const removeTurn = await say("Delete the contact Test User", remove);
  await startReview(remove);
  await onScreen(() => expect(button("Delete Test User")?.disabled).toBe(false));
  await press("Delete Test User");
  await onScreen(() => expect(button("Delete Test User")?.hasAttribute("data-alpha-review-send")).toBe(true));
  expect(testUser()).toBeDefined();
  const deletion = Promise.withResolvers<void>();
  world.telephony.holdContactDeletion = deletion.promise;
  await later(alpha, 119_900);
  await press("Delete Test User");
  await onScreen(() => expect(world.telephony.staged.map(({ phase }) => phase)).toEqual(["queued"]));
  await later(alpha, 150);
  expect(receiptFor(remove)?.acknowledged).toBe(false);
  expect(testUser()).toBeDefined();
  deletion.resolve();
  await later(alpha, 500);
  await hasReceipt(remove, { kind: "contact-write", status: "deleted" });
  await finishTurn(alpha, runtime, removeTurn);
  expect(testUser()).toBeUndefined();
  expect(people().some(({ displayName }) => displayName === nameAndNumber)).toBe(true);

  const abandon = { type: "contact_delete", query: "Shaw Walters" } satisfies DeviceOperation;
  const abandonTurn = await say("Delete the contact named Shaw Walters", abandon);
  await startReview(abandon);
  await onScreen(() => expect(button("Delete Shaw Walters")?.disabled).toBe(false));
  await goHome();
  await press("Delete Shaw Walters");
  await hasReceipt(abandon, { kind: "contact-write", status: "cancelled" });
  await finishTurn(alpha, runtime, abandonTurn);
  expect(shaw()).toBeDefined();
}, 300_000);

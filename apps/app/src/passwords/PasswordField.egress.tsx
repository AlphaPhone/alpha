// spec/app/passwords/index.md, "A typed password leaves the vault only into its own masked field, and to the vault by Save"; spec/app/passwords/entry.md, "Story: Write a password entry"
import { Input } from "@repo/ui";
import { Schema } from "effect";
import { declassifyToField } from "../../gen/app__passwords.ts";
import { Schemas as EntrySchemas, type SecretPassword } from "../../gen/app__passwords__entry.effect.vibe";
import { useTyped } from "../runtime/ui.tsx";

export interface PasswordFieldProps {
  readonly password: SecretPassword;
  readonly placeholder: string;
  readonly onType: (password: SecretPassword) => Promise<unknown> | undefined;
}

/** The entry form's masked password field, the one place a typed password is shown: what was typed, masked. */
export function PasswordField({ password, placeholder, onType }: PasswordFieldProps) {
  const [typed, type] = useTyped(declassifyToField(password), (p) => onType(Schema.decodeUnknownSync(EntrySchemas.SecretPassword)(p)));
  return (
    <Input
      id="pw-secret"
      aria-label="Password"
      type="password"
      value={typed}
      onChange={(e) => type(e.target.value)}
      placeholder={placeholder}
    />
  );
}

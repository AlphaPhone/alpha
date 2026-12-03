import { type Adb, ALPHA_PACKAGE } from "./device-adb.ts";

/** One event of one of Alpha's assistant audio players, as Android's audio service logged it, on the phone's clock. */
export interface OsPlayback {
  readonly phoneMs: number;
  readonly piid: number;
  readonly event: "started" | "paused" | "stopped";
}

/** The phone's calendar year and its offset from UTC in minutes, which the audio log's local stamps leave out. */
export interface PhoneZone {
  readonly year: number;
  readonly offsetMinutes: number;
}

/** The events of `package`'s USAGE_ASSISTANT players in a `dumpsys audio` print's "### Playback activity" log. */
export function playbackOf(dump: string, zone: PhoneZone, owner = ALPHA_PACKAGE): readonly OsPlayback[] {
  const start = dump.indexOf("### Playback activity");
  if (start < 0) return [];
  const lines = dump.slice(start).split("\n").slice(1);
  const players = new Set<number>();
  const out: OsPlayback[] = [];
  for (const line of lines) {
    if (line.startsWith("###")) break;
    const stamp = /^(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d):(\d\d\d) (.*)$/.exec(line);
    if (stamp === null) continue;
    const field = (at: number) => Number(stamp[at]);
    const tail = stamp[7] ?? "";
    const made = /^new player piid:(\d+) .*package:(\S+) .*usage=USAGE_ASSISTANT\b/.exec(tail);
    if (made !== null) {
      if (made[2] === owner) players.add(Number(made[1]));
      continue;
    }
    const happened = /^player piid:(\d+) event:(started|paused|stopped)\b/.exec(tail);
    if (happened === null || !players.has(Number(happened[1]))) continue;
    const phoneMs = Date.UTC(zone.year, field(1) - 1, field(2), field(3), field(4), field(5), field(6)) - zone.offsetMinutes * 60_000;
    out.push({ phoneMs, piid: Number(happened[1]), event: happened[2] as OsPlayback["event"] });
  }
  return out;
}

/** The phone's year and UTC offset now. */
export async function phoneZone(adb: Adb): Promise<PhoneZone> {
  const [year = "1970", zone = "+0000"] = (await adb.shell("date +'%Y %z'")).trim().split(/\s+/);
  const sign = zone.startsWith("-") ? -1 : 1;
  return { year: Number(year), offsetMinutes: sign * (Number(zone.slice(1, 3)) * 60 + Number(zone.slice(3, 5))) };
}

/** Alpha's assistant playback events the phone's audio service still holds. */
export async function readPlayback(adb: Adb, zone: PhoneZone): Promise<readonly OsPlayback[]> {
  return playbackOf(await adb.shell("dumpsys audio"), zone);
}

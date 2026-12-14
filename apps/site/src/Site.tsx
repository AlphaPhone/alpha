// spec/site/index.md, "Story: Walk through what Alpha does"
import { Button, Dialog, DialogContent, DialogDescription, DialogTitle, DialogTrigger, Mark, Switch, cn, focusRing } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { Archive, ArrowDown, ArrowUp, ArrowUpRight, BatteryFull, Calendar, Check, CheckCheck, ChevronLeft, ChevronRight, CirclePlay, File, Footprints, Inbox, Lock, type LucideIcon, Mail, MapPin, Menu, Mic, Pause, Play, Plus, RefreshCw, Search, Send, Share2, Signal, Smartphone, Star, Wifi, X } from "lucide-react";
import { type ComponentProps, type ReactNode, useRef, useState } from "react";
import type { Machine } from "../gen/site.effect.vibe";
import { useMachine } from "../gen/site.react.ts";
import { type Chapter, type Demo, type Scene, chapterFor, during, initial, screen, shows, talking } from "../gen/site.ts";
import s from "./Showcase.module.css";

export interface SiteProps {
  runtime: ManagedRuntime.ManagedRuntime<Machine, unknown>;
}

type Talk = Extract<Scene, "Day" | "Coffee" | "Mail">;

const source = "https://github.com/eliza-research/alpha";
const enter = "motion-safe:animate-[enter_460ms_cubic-bezier(0.19,1,0.22,1)_both]";
const grow = "motion-safe:animate-[grow_460ms_cubic-bezier(0.19,1,0.22,1)_both]";
const fade = "motion-safe:animate-[fade_320ms_ease-out_both]";
const reveal = "motion-safe:animate-[reveal_900ms_steps(22)_both]";
const caps = "font-bold tracking-caps uppercase";
const cinema = "dark";
const opened = "transition-[opacity,scale,visibility] duration-slow ease-standard motion-reduce:transition-none";
const round = "grid size-44 shrink-0 place-items-center rounded-full bg-secondary";

const talks: readonly Talk[] = ["Day", "Coffee", "Mail"];

const asked = {
  Day: "What’s on today?",
  Coffee: "Coffee near lunch?",
  Menu: "Show me their menu",
  Mail: "What needs me?",
};

const events = [
  { at: "13:00", time: "1:00 PM", title: "Lunch · Priya on Guerrero St", from: 3, next: false },
  { at: "15:00", time: "3:00 PM", title: "Design review · Video call", from: 4, next: true },
];

const places = [
  { name: "Fog & Filter", walk: "3 min", from: 4, spot: "top-[38%] left-[62%]" },
  { name: "Paper Crane Coffee", walk: "4 min", from: 5, spot: "top-[61%] left-[22%]" },
  { name: "Second Sun", walk: "5 min", from: 6, spot: "top-[55%] left-[84%]" },
];

const mail = [
  { initials: "DO", sender: "Dana Okafor", subject: "Tomorrow’s shoot", gist: "New studio and a later start. Both OK?", time: "10:02 AM", needs: 3 },
  { initials: "MC", sender: "Maya Chen", subject: "Notes for the 3:00 review", gist: "Pages 6 to 9 are the ones to read first.", time: "9:55 AM" },
  { initials: "NP", sender: "Northpoint", subject: "Partner dinner", gist: "Wants a date for the partner dinner by Friday.", time: "9:51 AM", needs: 4 },
  { initials: "SR", sender: "Sam Reyes", subject: "Standup notes", gist: "Build 0.9 goes to beta on Monday.", time: "9:48 AM" },
  { initials: "BO", sender: "Building office", subject: "Water shut-off", gist: "Can you let the plumber in at 9 on Thursday?", time: "9:05 AM", needs: 5 },
  { initials: "CA", sender: "Coastline Air", subject: "Your trip to Portland", gist: "Saturday, 8:40 AM. Seat 7A.", time: "Mon" },
];

const menu = [
  { name: "Flat white", price: "4.50" },
  { name: "Pour over", price: "5.00" },
  { name: "Cortado", price: "4.25" },
  { name: "Almond croissant", price: "4.75" },
];

const spoken = ["Take a note.", "The studio", "gate code", "is 4417."];

function GitHub(props: ComponentProps<"svg">) {
  return (
    <svg aria-hidden viewBox="0 0 16 16" fill="currentColor" {...props}>
      <path d="M8 0C3.58 0 0 3.58 0 8c0 3.54 2.29 6.53 5.47 7.59.4.07.55-.17.55-.38 0-.19-.01-.82-.01-1.49-2.01.37-2.53-.49-2.69-.94-.09-.23-.48-.94-.82-1.13-.28-.15-.68-.52-.01-.53.63-.01 1.08.58 1.23.82.72 1.21 1.87.87 2.33.66.07-.52.28-.87.51-1.07-1.78-.2-3.64-.89-3.64-3.95 0-.87.31-1.59.82-2.15-.08-.2-.36-1.02.08-2.12 0 0 .67-.21 2.2.82.64-.18 1.32-.27 2-.27s1.36.09 2 .27c1.53-1.04 2.2-.82 2.2-.82.44 1.1.16 1.92.08 2.12.51.56.82 1.27.82 2.15 0 3.07-1.87 3.75-3.65 3.95.29.25.54.73.54 1.48 0 1.07-.01 1.93-.01 2.2 0 .21.15.46.55.38A8.01 8.01 0 0 0 16 8c0-4.42-3.58-8-8-8z" />
    </svg>
  );
}

function Orb({ className }: { className: string }) {
  return (
    <span className={cn("grid shrink-0 place-items-center rounded-full bg-alpha", className)}>
      <Mark aria-hidden className="size-[58%] text-alpha-foreground" />
    </span>
  );
}

function Touch({ light = false, className }: { light?: boolean; className?: string }) {
  return <span data-touch className={cn("pointer-events-none absolute top-1/2 left-1/2 size-46 -translate-1/2 rounded-full motion-safe:animate-[touch_800ms_ease-out_both] motion-reduce:hidden", light ? "bg-primary-foreground/50" : "bg-foreground/30", className)} />;
}

function Working({ children }: { children: ReactNode }) {
  return (
    <span data-typing className="flex h-20.5 items-center gap-8 text-muted-foreground">
      <span className="flex items-center gap-4">
        {[0, 130, 260].map((delay) => <i key={delay} className="size-5.5 rounded-full bg-primary motion-safe:animate-[typing_900ms_ease-in-out_infinite]" style={{ animationDelay: `${delay}ms` }} />)}
      </span>
      {children}
    </span>
  );
}

function Part({ turn = false, children }: { turn?: boolean; children: ReactNode }) {
  return (
    <div className={cn("grid shrink-0 grid-rows-[1fr]", grow)}>
      <div className={cn("flex min-h-0 flex-col overflow-hidden", turn ? "pt-16" : "pt-8")}>{children}</div>
    </div>
  );
}

function Said({ children }: { children: ReactNode }) {
  return (
    <Part turn>
      <p className="max-w-[86%] self-end bg-primary px-14 py-10 font-medium text-primary-foreground [border-radius:--spacing(20)_--spacing(20)_--spacing(6)_--spacing(20)]">{children}</p>
    </Part>
  );
}

function Answer({ working, children }: { working?: string | false; children: ReactNode }) {
  return (
    <Part>
      <div className="flex min-h-22 items-start gap-8 px-2 pt-2 font-medium">
        <Orb className="mt-1.5 size-18" />
        {working ? <Working>{working}</Working> : <span className={fade}>{children}</span>}
      </div>
    </Part>
  );
}

function Chip({ go = false, className, children }: { go?: boolean; className?: string; children: ReactNode }) {
  return <span className={cn("relative inline-flex h-40 items-center gap-6 rounded-full px-16 font-semibold transition-transform duration-base ease-standard [font-size:--spacing(14)]", go ? "bg-alpha text-alpha-foreground" : "bg-secondary", className)}>{children}</span>;
}

// spec/site/index.md, "A part of a scene shows from its beat on, a part of a kept scene whole, and what passes only during its beats"
function Turn({ demo, scene }: { demo: Demo; scene: Talk }) {
  const at = (from: number) => shows(demo, scene, from);
  const passing = (from: number, until: number) => during(demo, scene, from, until);
  switch (scene) {
    case "Day":
      return (
        <>
          {at(0) && <Said>{asked.Day}</Said>}
          {at(1) && <Answer working={passing(1, 2) && "Checking your calendar"}>Two things this afternoon.</Answer>}
          {events.filter((event) => at(event.from)).map((event) => (
            <Part key={event.at}>
              <div className={cn("flex min-h-58 items-center gap-12 px-14 py-9 [border-radius:--spacing(16)] [font-size:--spacing(14.5)]", event.next ? "bg-alpha text-alpha-foreground" : "bg-secondary")}>
                <time dateTime={event.at} className={cn("w-60 shrink-0 tabular-nums [font-size:--spacing(12.5)]", event.next ? "text-alpha-foreground/80" : "text-muted-foreground")}>{event.time}</time>
                <strong className="font-semibold text-balance">{event.title}</strong>
              </div>
            </Part>
          ))}
        </>
      );
    case "Coffee":
      return (
        <>
          {at(1) && <Said>{asked.Coffee}</Said>}
          {at(2) && <Answer working={passing(2, 3) && "Looking near Guerrero St"}>Three within a five-minute walk.</Answer>}
          {places.filter((place) => at(place.from)).map((place, index) => (
            <Part key={place.name}>
              <div className={cn("relative flex items-center gap-11 px-12 py-10 transition-colors duration-base ease-standard [border-radius:--spacing(16)] [font-size:--spacing(14.5)]", index === 0 && passing(7, 8) ? "bg-accent" : "bg-secondary")}>
                <b className={cn("grid size-22 shrink-0 place-items-center rounded-full font-bold [font-size:--spacing(11.5)]", index === 0 ? "bg-alpha text-alpha-foreground" : "bg-foreground text-background")}>{index + 1}</b>
                <strong className="flex-1 font-semibold">{place.name}</strong>
                <span className="text-muted-foreground [font-size:--spacing(13)]">{place.walk}</span>
                {index === 0 && passing(7, 8) && <Touch />}
              </div>
            </Part>
          ))}
        </>
      );
    case "Mail":
      return (
        <>
          {at(0) && <Said>{asked.Mail}</Said>}
          {at(1) && <Answer working={passing(1, 2) && "Reading your inbox"}>Three need you. The other 41 can wait.</Answer>}
          {mail.filter((message) => message.needs !== undefined && at(message.needs)).map((message) => (
            <Part key={message.sender}>
              <div className="flex items-center gap-11 bg-secondary px-12 py-10 [border-radius:--spacing(16)] [font-size:--spacing(14.5)]">
                <span className="grid size-36 shrink-0 place-items-center rounded-full bg-background font-bold [font-size:--spacing(11.5)]">{message.initials}</span>
                <span>
                  <strong className="block font-semibold">{message.sender}</strong>
                  <small className="block text-muted-foreground [font-size:--spacing(12.5)]">{message.gist}</small>
                </span>
              </div>
            </Part>
          ))}
          {at(5) && (
            <Part>
              <div className="flex gap-8 pt-2">
                <Chip go className={cn(passing(6, 7) && "scale-94")}>
                  Draft replies
                  {passing(6, 7) && <Touch light />}
                </Chip>
                <Chip>Show all</Chip>
              </div>
            </Part>
          )}
          {at(7) && <Answer working={passing(7, 8) && "Drafting three replies"}>{at(10) ? "Two more drafts are ready." : "Here’s the first. Send it?"}</Answer>}
          {at(8) && (
            <Part>
              <div className="border border-border bg-background p-14 [border-radius:--spacing(22)]">
                <div className={cn("flex items-center gap-7 text-muted-foreground [font-size:--spacing(11)]", caps)}>
                  <Mail className="size-15" />
                  Reply
                </div>
                <p className="mt-12 font-semibold"><span className="mr-6 font-normal text-muted-foreground">To</span>Dana Okafor</p>
                <p className="mt-8 bg-secondary px-13 py-11 [border-radius:--spacing(14)]">Both changes work for me. See you there!</p>
                <div className="mt-12 flex h-40 items-center justify-end gap-8">
                  {at(10)
                    ? <span data-sent className={cn("flex items-center gap-6 font-semibold text-ok [font-size:--spacing(14)]", fade)}><CheckCheck className="size-18" />Sent</span>
                    : (
                      <>
                        <Chip>Cancel</Chip>
                        <Chip go className={cn(passing(9, 10) && "scale-94")}>
                          <Send className="size-16" />
                          Send
                          {passing(9, 10) && <Touch light />}
                        </Chip>
                      </>
                    )}
                </div>
              </div>
            </Part>
          )}
        </>
      );
    default: {
      const _exhaustive: never = scene;
      return _exhaustive;
    }
  }
}

function App({ on, className, children }: { on: boolean; className?: string; children: ReactNode }) {
  return <div className={cn("absolute inset-0 bg-background", opened, on ? "opacity-100" : "invisible scale-95 opacity-0", className)}>{children}</div>;
}

function Bar({ title }: { title: string }) {
  return (
    <div className="flex h-76 items-center gap-12 px-16 pt-40">
      <ChevronLeft className="size-22" />
      <strong className="flex-1 font-semibold [font-size:--spacing(19)]">{title}</strong>
    </div>
  );
}

// spec/site/index.md, "Each scene plays on Home, in Maps, in the Browser or in the Inbox"
function Screens({ demo }: { demo: Demo }) {
  const on = screen(demo.scene);
  return (
    <div className={cn("absolute inset-0 transition-[scale,opacity] duration-slow ease-standard motion-reduce:transition-none", talking(demo) && "scale-97 opacity-60")}>
      <App on={on === "Home"}>
        <img className="absolute inset-0 size-full" src="/media/launcher.webp" loading="lazy" width="720" height="1616" alt="" />
        {during(demo, "Apps", 1, 2) && <Touch className="top-[24%]" />}
      </App>

      <App on={on === "Maps"} className="overflow-hidden bg-accent">
        <img src="/media/mission.svg" width="360" height="808" alt="" loading="lazy" className="absolute inset-0 size-full" />
        <b className="absolute top-[47%] left-[50%] grid size-34 -translate-1/2 place-items-center rounded-full bg-primary/15">
          <i className="size-14 rounded-full border-background bg-primary [border-style:solid] [border-width:--spacing(3)]" />
        </b>
        {shows(demo, "Maps", 0) && places.map((place, index) => (
          <b key={place.name} className={cn("absolute -mt-14 -ml-14 grid size-28 place-items-center rounded-full font-bold shadow-sm motion-safe:animate-[drop_520ms_cubic-bezier(0.19,1,0.22,1)_both] [font-size:--spacing(13)]", index === 0 ? "bg-alpha text-alpha-foreground" : "bg-foreground text-background", place.spot)} style={{ animationDelay: `${260 + index * 140}ms` }}>{index + 1}</b>
        ))}
        <div className="absolute inset-x-12 top-36 flex h-52 items-center gap-12 rounded-full bg-background px-18 shadow-lg">
          <ChevronLeft className="size-22" />
          <span className="font-medium">Fog &amp; Filter</span>
        </div>
        {shows(demo, "Maps", 1) && (
          <div className={cn("absolute inset-x-0 bottom-0 bg-background px-20 pt-22 pb-112 shadow-sheet [border-radius:--spacing(28)_--spacing(28)_0_0]", enter)}>
            <strong className="block font-display leading-none font-light [font-size:--spacing(34)] [letter-spacing:-0.03em]">Fog &amp; Filter</strong>
            <span className="mt-6 block text-muted-foreground [font-size:--spacing(14)]">Coffee · 3 min walk · Open until 6</span>
            <div className="mt-16 flex items-center gap-8">
              <span className="flex h-44 flex-1 items-center justify-center gap-8 rounded-full bg-primary font-semibold text-primary-foreground"><Footprints className="size-19" />Directions</span>
              <span className={round}><Star className="size-19" /></span>
              <span className={round}><Share2 className="size-19" /></span>
            </div>
          </div>
        )}
      </App>

      <App on={on === "Menu"}>
        <Bar title="Browser" />
        <div className="relative mx-16 mt-10 flex h-44 items-center gap-8 overflow-hidden rounded-full bg-secondary px-16 text-muted-foreground [font-size:--spacing(13.5)]">
          <Lock className="size-14" />
          fogandfilter.example/menu
          {during(demo, "Menu", 0, 1) && <i className="absolute inset-x-0 bottom-0 h-2 origin-left bg-primary motion-safe:animate-[load_800ms_ease-out_both]" />}
        </div>
        {shows(demo, "Menu", 1) && (
          <div className={cn("px-20 pt-22", fade)}>
            <img src="/media/espresso.webp" width="940" height="558" loading="lazy" alt="" className="h-132 w-full object-cover [border-radius:--spacing(20)]" />
            <strong className="mt-20 block font-display leading-none font-light [font-size:--spacing(34)] [letter-spacing:-0.03em]">Fog &amp; Filter</strong>
            <span className={cn("mt-18 block text-muted-foreground [font-size:--spacing(11)]", caps)}>Menu</span>
            <ul className="mt-6">
              {menu.map(({ name, price }) => (
                <li key={name} className="flex justify-between border-b border-border py-11">
                  <span className="font-medium">{name}</span>
                  <span className="text-muted-foreground tabular-nums">{price}</span>
                </li>
              ))}
            </ul>
          </div>
        )}
      </App>

      <App on={on === "Inbox"}>
        <div className="flex h-76 items-center gap-12 px-16 pt-40">
          <ChevronLeft className="size-22" />
          <strong className="flex-1 font-semibold [font-size:--spacing(19)]">Inbox</strong>
          <RefreshCw className="size-19" />
          <Search className="ml-10 size-19" />
          <Plus className="ml-10 size-21" />
        </div>
        <div className="mt-10 flex gap-8 px-16 font-semibold [font-size:--spacing(13)]">
          <span className="flex h-36 items-center gap-6 rounded-full bg-foreground px-14 text-background"><Inbox className="size-15" />Inbox</span>
          <span className="flex h-36 items-center gap-6 rounded-full bg-secondary px-14"><Send className="size-15" />Sent</span>
          <span className="flex h-36 items-center gap-6 rounded-full bg-secondary px-14"><Archive className="size-15" />Archive</span>
        </div>
        <ul className="mt-12 px-16">
          {mail.map((message) => (
            <li key={message.sender} className="flex items-start gap-12 py-9">
              <span className="grid size-38 shrink-0 place-items-center rounded-full bg-secondary font-bold [font-size:--spacing(11.5)]">{message.initials}</span>
              <span className="min-w-0 flex-1 [font-size:--spacing(14)]">
                <span className="flex items-baseline justify-between gap-8">
                  <strong className={message.needs === undefined ? "font-medium" : "font-bold"}>{message.sender}</strong>
                  <small className="text-muted-foreground [font-size:--spacing(11.5)]">{message.time}</small>
                </span>
                <span className="flex items-center justify-between gap-8">
                  <span className={cn("truncate", message.needs !== undefined && "font-semibold")}>{message.subject}</span>
                  {message.needs !== undefined && <i className="size-7 shrink-0 rounded-full bg-primary" />}
                </span>
                <small className="block truncate text-muted-foreground [font-size:--spacing(12.5)]">{message.gist}</small>
              </span>
            </li>
          ))}
        </ul>
      </App>
    </div>
  );
}

function Dock({ demo }: { demo: Demo }) {
  const open = talking(demo);
  const typed = during(demo, "Home", 1, 2) ? asked.Day : during(demo, "Coffee", 0, 1) ? asked.Coffee : during(demo, "Maps", 2, 3) ? asked.Menu : during(demo, "Inbox", 2, 3) ? asked.Mail : undefined;
  const opening = during(demo, "Maps", 3, 4) || during(demo, "Menu", 0, 1);
  return (
    <div data-sheet={open ? "open" : "closed"} className="absolute inset-x-0 bottom-0 flex max-h-[calc(100%_-_--spacing(48))] flex-col bg-card shadow-sheet [border-radius:--spacing(28)_--spacing(28)_0_0]">
      <span className="absolute top-8 left-1/2 h-4 w-36 -translate-x-1/2 rounded-full bg-border" />
      <div className={cn("mt-18 grid min-h-0 transition-[grid-template-rows] duration-slow ease-standard motion-reduce:transition-none", open ? "grid-rows-[1fr]" : "grid-rows-[0fr]")}>
        <div className="mx-14 flex min-h-0 flex-col justify-end overflow-hidden">
          {talks.map((scene) => <Turn key={scene} demo={demo} scene={scene} />)}
        </div>
      </div>
      <i className="pointer-events-none absolute inset-x-0 top-18 h-14 bg-linear-to-b from-card to-transparent" />
      <div className="relative mx-10 mt-12 mb-16 flex h-56 shrink-0 items-center gap-10 rounded-full bg-secondary pr-8 pl-8 text-muted-foreground">
        <Orb className="size-40" />
        {typed !== undefined && <span key={typed} data-draft className={cn("min-w-0 flex-1 truncate text-foreground", reveal)}>{typed}</span>}
        {typed === undefined && opening && <Working>Opening their menu</Working>}
        {typed === undefined && !opening && (shows(demo, "Menu", 1)
          ? <span className={cn("flex min-w-0 flex-1 items-center gap-6 truncate", fade)}><Check className="size-17 text-ok" />Opened their menu</span>
          : <span className="min-w-0 flex-1 truncate">Ask Alpha</span>)}
        {opening && <span className="flex-1" />}
        <span className={cn("relative grid size-40 shrink-0 place-items-center rounded-full", typed === undefined ? "text-foreground" : "bg-foreground text-background")}>
          {typed === undefined ? <Mic className="size-21" /> : <ArrowUp className="size-19" />}
          {during(demo, "Note", 0, 1) && <Touch />}
        </span>
        {(during(demo, "Home", 1, 2) || during(demo, "Maps", 2, 3) || during(demo, "Inbox", 2, 3)) && <Touch className="left-[40%]" />}
      </div>
    </div>
  );
}

function Phone({ demo }: { demo: Demo }) {
  const heard = (from: number) => shows(demo, "Note", from);
  return (
    <div
      role="img"
      aria-label="An Alpha phone in a staged demo. It answers a question about the day, finds coffee and opens it in Maps, opens the menu in the Browser, sums up the Inbox, asks before it sends a reply and takes a spoken note."
      data-scene={demo.scene}
      data-screen={screen(demo.scene)}
      className={cn(cinema, s.phone)}
    >
      <div className="@container relative size-full overflow-hidden bg-background text-foreground select-none [border-radius:12.4%/5.8%]">
        <div aria-hidden className="absolute inset-0 leading-snug [--spacing:calc(100cqw/360)] [font-size:--spacing(15)]">
          <span className="absolute top-13 left-1/2 z-10 size-11 -translate-x-1/2 rounded-full bg-background ring-1 ring-border" />
          <Screens demo={demo} />
          {screen(demo.scene) !== "Home" && <div className={s.indicators}>10:08 <span><Signal /><Wifi /><BatteryFull /></span></div>}
          <Dock demo={demo} />

          <div className={cn("absolute inset-0 flex flex-col items-center bg-background px-26 pt-84 pb-36 transition-opacity duration-slow ease-standard motion-reduce:transition-none", heard(1) ? "opacity-100" : "invisible opacity-0")}>
            {heard(1) && (
              <>
                <span className={cn("text-muted-foreground [font-size:--spacing(11)]", caps)}>Listening</span>
                <span className="relative mt-64 grid place-items-center">
                  {[0, 1100].map((delay) => <i key={delay} className="absolute inset-0 rounded-full bg-primary opacity-0 motion-safe:animate-[listen_2200ms_ease-out_infinite]" style={{ animationDelay: `${delay}ms` }} />)}
                  <Orb className="relative size-132" />
                </span>
                <p className="mt-66 min-h-110 text-center font-display leading-tight font-light text-balance [font-size:--spacing(29)]">
                  {spoken.filter((_, index) => heard(index + 2)).map((words) => <span key={words} className={fade}>{words} </span>)}
                </p>
                {heard(6) && (
                  <div className={cn("mt-auto flex items-center gap-12 self-stretch bg-secondary px-16 py-14 [border-radius:--spacing(20)]", enter)}>
                    <File className="size-22" />
                    <span className="flex-1">
                      <strong className="block font-semibold">Studio gate code</strong>
                      <small className="block text-muted-foreground [font-size:--spacing(12.5)]">Saved to Notes</small>
                    </span>
                    <Check className="size-22 text-ok" />
                  </div>
                )}
              </>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}

// spec/site/index.md, "Choosing a chapter starts its first scene and plays from the first beat"
const chapters = [
  { part: "Schedule", label: "Calendar", question: asked.Day, detail: "Two plans this afternoon. Lunch with Priya at one, then a design review at three.", icon: Calendar },
  { part: "Nearby", label: "Nearby", question: asked.Coffee, detail: "Alpha finds three cafés near lunch on Guerrero Street, then opens the closest one in Maps and pulls up its menu.", icon: MapPin },
  { part: "Replies", label: "Inbox", question: asked.Mail, detail: "Out of 44 messages, three need a reply. Alpha drafts the first one and waits for you to send it.", icon: Mail },
  { part: "Dictation", label: "Notes", question: spoken[0], detail: "Say the gate code while you’re in another app. Alpha saves it in Notes, ready for your next visit.", icon: Mic },
] satisfies readonly { part: Chapter; label: string; question: string; detail: string; icon: LucideIcon }[];

// spec/site/index.md, "Story: Walk through what Alpha does"
function Walkthrough({ runtime }: SiteProps) {
  const { state, can, send } = useMachine(runtime);
  const demo = state ?? initial;
  const selected = chapterFor(demo.scene);
  const pause = { type: "pause", now: 0 } as const;
  const resume = { type: "resume", now: 0 } as const;
  return (
    <section id="ask" className={s.walkthrough} aria-labelledby="ask-heading" data-paused={demo.paused}>
      <div className={cn(s.page, s.showcase)}>
        <div className={s.intro}>
          <h2 id="ask-heading" className={s.title}>Ask <em className="font-display">Alpha.</em></h2>
          <p className={s.lead}>Start with your calendar. Find a coffee spot near lunch. Keep the conversation going across apps.</p>
        </div>
        <div className={s.options} role="group" aria-label="Choose a demo">
          {chapters.map(({ part, label, question, detail, icon: Icon }) => {
            const active = selected === part;
            const action = { type: "choose", part, now: 0 } as const;
            return (
              <button
                key={part}
                type="button"
                className={cn(s.chapter, focusRing)}
                data-story='spec/site/index.md, "Story: Walk through what Alpha does"'
                data-quint="choose"
                aria-label={`${label} — ${question}`}
                aria-description={detail}
                aria-pressed={active}
                aria-controls="walkthrough"
                disabled={state !== undefined && !can(action)}
                onClick={() => void send(action)}
              >
                <Icon aria-hidden strokeWidth={1.65} />
                <span className={s.topic}>{label}</span>
                <span className={s.question}>{question}</span>
                <ChevronRight aria-hidden className={s.more} />
                <span className={s.expand}><span>{detail}</span></span>
              </button>
            );
          })}
        </div>
        <div id="walkthrough" className={s.handset} data-part={selected}>
          <div className={s.glow} aria-hidden />
          <Phone demo={demo} />
          <div className={s.playback}>
            {demo.paused ? (
              <Button
                size="icon"
                variant="outline"
                data-story='spec/site/index.md, "Story: Walk through what Alpha does"'
                data-quint="resume"
                aria-label="Resume demo"
                disabled={state !== undefined && !can(resume)}
                onClick={() => void send(resume)}
              ><Play aria-hidden fill="currentColor" /></Button>
            ) : (
              <Button
                size="icon"
                variant="outline"
                data-story='spec/site/index.md, "Story: Walk through what Alpha does"'
                data-quint="pause"
                aria-label="Pause demo"
                disabled={state !== undefined && !can(pause)}
                onClick={() => void send(pause)}
              ><Pause aria-hidden fill="currentColor" /></Button>
            )}
          </div>
        </div>
        <div className={s.summary} aria-hidden>
          {chapters.map(({ part, question, detail }) => (
            <div hidden={selected !== part} key={part}>
              <strong>{question}</strong>
              <p>{detail}</p>
            </div>
          ))}
        </div>
      </div>
    </section>
  );
}

// spec/site/index.md, "Story: Walk through what Alpha does"
const navigation = [
  { href: "#ask", label: "Ask Alpha" },
  { href: "#films", label: "Films" },
  { href: "#system", label: "Inside the OS" },
  { href: "#source", label: "Open source" },
  { href: "#faq", label: "FAQ" },
];

const releases = "https://github.com/AlphaPhone/alpha/releases/latest";
const clockSource = "https://github.com/AlphaPhone/alpha/blob/develop/apps/app/android/alpha-native/alpha-apps/clock/src/main/java/ai/alphacompute/nativeapp/clock/ClockScreen.kt#L312-L321";

function Brand() {
  return <a href="#overview" aria-label="Alpha home" className={cn(s.brand, focusRing)}><Mark aria-hidden />Alpha</a>;
}

function Header() {
  const [expanded, setExpanded] = useState(false);
  const menuRef = useRef<HTMLButtonElement>(null);
  return (
    <header
      className={cn(cinema, "bg-background text-foreground", s.header)}
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) setExpanded(false);
      }}
      onKeyDown={(event) => {
        if (event.key === "Escape" && expanded) {
          setExpanded(false);
          menuRef.current?.focus();
        }
      }}
    >
      <div className={cn(s.page, s.navbar)} onClick={(event) => {
        if (event.target instanceof Element && event.target.closest("a")) setExpanded(false);
      }}>
        <Brand />
        <Button
          ref={menuRef}
          className={s.toggle}
          size="icon"
          variant="ghost"
          aria-expanded={expanded}
          aria-controls="sections"
          aria-label={expanded ? "Close menu" : "Open menu"}
          onClick={() => setExpanded(!expanded)}
        >
          {expanded ? <X aria-hidden /> : <Menu aria-hidden />}
        </Button>
        <nav id="sections" aria-label="Sections" data-expanded={expanded} className={s.links}>
          {navigation.map(({ href, label }) => <a href={href} key={href} className={focusRing}>{label}</a>)}
        </nav>
        <Button asChild size="sm" variant="secondary" className={s.github}>
          <a href={source} aria-label="Alpha source on GitHub"><GitHub />GitHub<ArrowUpRight aria-hidden /></a>
        </Button>
      </div>
    </header>
  );
}

const coffee = { id: "coffee", image: "espresso", title: "Before the Coffee’s Done", length: "0:46", prompt: "Get me ready for today." };
const films = [
  coffee,
  { id: "replay", image: "liveball", title: "No Spoilers", length: "0:29", prompt: "Find last night’s game. Don’t tell me who won." },
  { id: "jam", image: "shred", title: "Paper Jam", length: "0:21", prompt: "Find the receipt for my shredder." },
];

type FilmProps = { film: (typeof films)[number]; feature?: boolean };

function Film({ film, feature = false }: FilmProps) {
  const ref = useRef<HTMLButtonElement>(null);
  const src = `/media/${film.id}.mp4`;
  const player = (play: boolean) => (
    <video autoPlay={play} controls playsInline preload="none" src={src} aria-label={film.title} poster={play ? undefined : `/media/${film.image}.webp`}>
      <track src={`/media/${film.id}.vtt`} srcLang="en" kind="captions" label="English" />
      <a href={src}>Open the film</a>
    </video>
  );
  return (
    <div className={feature ? s.trailer : s.short}>
      <Dialog>
        <DialogTrigger asChild>
          {feature ? (
            <Button variant="ghost" className={s.play} ref={ref}>
              <CirclePlay aria-hidden strokeWidth={1.6} />Watch the film
            </Button>
          ) : (
            <button ref={ref} type="button" className={cn(s.poster, focusRing)} aria-label={`Play ${film.title}`} aria-describedby={`${film.id}-quote ${film.id}-length`}>
              <span className={s.still}>
                <img src={`/media/${film.image}.webp`} loading="lazy" decoding="async" width="960" height="960" alt="" />
                <span className={s.watch}><Play aria-hidden fill="currentColor" /></span>
                <span id={`${film.id}-length`} className={s.length}>{film.length}</span>
              </span>
              <strong>{film.title}</strong>
              <span id={`${film.id}-quote`} className={s.quote}>“{film.prompt}”</span>
            </button>
          )}
        </DialogTrigger>
        <DialogContent
          closeLabel="Close film"
          className={cn(cinema, s.theater)}
          overlayClassName={s.scrim}
          onCloseAutoFocus={(event) => {
            event.preventDefault();
            ref.current?.focus({ preventScroll: true });
          }}
        >
          <DialogTitle>{film.title}</DialogTitle>
          <DialogDescription>Concept film · {film.length}</DialogDescription>
          {player(true)}
        </DialogContent>
      </Dialog>
      <noscript>
        {feature ? <a className={s.fallback} href="#films">Watch the film</a> : (
          <figure className={s.fallback}>
            {player(false)}
            <figcaption>{film.title} · Concept film</figcaption>
          </figure>
        )}
      </noscript>
    </div>
  );
}

function Screening() {
  return (
    <section id="films" className={cn(s.page, s.screening)} aria-labelledby="films-heading">
      <h2 id="films-heading" className={s.title}>Alpha <em className="font-display">shorts.</em></h2>
      <div className={s.films}>
        {films.map((film) => <Film key={film.id} film={film} />)}
      </div>
    </section>
  );
}

// spec/site/index.md, "Choosing a chapter starts its first scene and plays from the first beat"
function DemoLink({ runtime, part, ...props }: SiteProps & { part: Chapter } & ComponentProps<"a">) {
  const { can, send } = useMachine(runtime, (demo) => demo?.started);
  return (
    <a
      {...props}
      href="#ask"
      data-story='spec/site/index.md, "Story: Walk through what Alpha does"'
      data-quint="choose"
      onClick={(event) => {
        if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
        const action = { type: "choose", part, now: 0 } as const;
        if (can(action)) void send(action);
      }}
    />
  );
}

function Introduction({ runtime }: SiteProps) {
  return (
    <section className={cn(cinema, "bg-background text-foreground", s.stage)} aria-labelledby="intro-heading">
      <div className={cn(s.page, s.hero)}>
        <div className={s.pitch}>
          <h1 id="intro-heading" className={s.headline}>Your phone.<br /><em className="font-display">Your agent.</em></h1>
          <p>An open-source mobile OS with a personal AI agent that works across your apps.</p>
          <div className={s.actions}>
            <Button asChild size="lg" className={s.explore}>
              <DemoLink runtime={runtime} part="Schedule">Try the demo<ArrowDown aria-hidden /></DemoLink>
            </Button>
            <Film film={coffee} feature />
          </div>
        </div>
        <div className={s.product} aria-hidden>
          <picture>
            <source srcSet="/media/handset.webp" media="(prefers-reduced-motion: reduce)" />
            <img src="/media/first.webp" width="1440" height="1440" alt="" fetchPriority="high" />
          </picture>
          <video width="1440" height="1440" muted autoPlay playsInline disablePictureInPicture preload="none" tabIndex={-1}>
            <source src="/media/wake-small.mp4" type="video/mp4" media="(prefers-reduced-motion: no-preference) and (max-width: 740px)" />
            <source src="/media/wake.mp4" type="video/mp4" media="(prefers-reduced-motion: no-preference)" />
          </video>
        </div>
        <a href={releases} className={cn(s.status, focusRing)}>
          <Smartphone aria-hidden strokeWidth={1.5} />
          Pixel 10a <span aria-hidden>·</span> Installation status
          <ArrowUpRight aria-hidden />
        </a>
      </div>
    </section>
  );
}

const layers = [
  { id: "apps", title: "Native apps", detail: "Ask Alpha from Calendar, Messages, Inbox or Files. The agent can use what’s on screen to understand what you mean." },
  { id: "agent", title: "The personal agent", detail: "The agent runs on your phone. Its memory and conversation history live there, too. Cloud models can help with reasoning and speech." },
  { id: "android", title: "Android at the core", detail: "Alpha builds on the Android Open Source Project, from the system image to the home screen that greets you." },
];

function System() {
  return (
    <section id="system" className={cn(cinema, "bg-background text-foreground", s.system)} aria-labelledby="system-heading">
      <div className={cn(s.page, s.inside)}>
        <h2 className={s.title} id="system-heading">A whole OS. <br /><em className="font-display">Built around AI.</em></h2>
        <div className={s.layers}>
          {layers.map(({ id, title, detail }) => (
            <details key={id} name="software" className={s.layer} data-layer={id}>
              <summary className={focusRing}>{title}<Plus aria-hidden strokeWidth={1.6} /></summary>
              <p>{detail}</p>
            </details>
          ))}
        </div>
        <figure className={s.stack} role="img" aria-label="The native app surface, resident agent and Android system shown as separate layers.">
          {layers.map(({ id }) => (
            <img key={id} loading="lazy" decoding="async" src={`/media/${id}.webp`} alt="" data-plate={id} width="1600" height="800" />
          ))}
        </figure>
      </div>
    </section>
  );
}

function Source() {
  const [nap, setNap] = useState(true);
  return (
    <section id="source" className={s.source} aria-labelledby="source-heading">
      <div className={cn(s.page, s.workbench)}>
        <div className={s.edit}>
          <h2 className={s.title} id="source-heading">Make it <br /><em className="font-display">yours.</em></h2>
          <p className={s.lead}>Want a 20-minute nap button? Add one line to Clock.<span className={s.prompt}> Flip the switch to try it.</span></p>
          <div className={s.example} data-nap={nap}>
            <code><span aria-hidden>+</span> "Nap" to 1200L,</code>
            <Switch checked={nap} onCheckedChange={setNap} aria-label="Preview the nap preset" aria-controls="clock-preview" />
          </div>
          <a className={cn(s.link, focusRing)} href={clockSource}>View Clock source<ArrowUpRight aria-hidden /></a>
        </div>
        <div id="clock-preview" className={s.studio}>
          <div className={cn(cinema, s.clock)}>
            <div className={s.glass}>
              <span className={s.statusbar} aria-hidden>
                2:00 <span><Signal /><Wifi /><BatteryFull /></span>
              </span>
              <img loading="lazy" src="/media/clock.webp" alt="Original Clock with minute presets and no timers" width="2160" height="1810" aria-hidden={nap} />
              <img loading="lazy" src="/media/nap.webp" alt="Modified Clock with a Nap preset and a timer set to 20 minutes" width="2160" height="1810" aria-hidden={!nap} />
            </div>
          </div>
        </div>
      </div>
    </section>
  );
}

const questions = (runtime: SiteProps["runtime"]) => [
  {
    title: "Is Alpha an app or an operating system?",
    answer: <>Alpha is an operating system built on Android. It includes the launcher, native apps and a resident AI agent. The launcher can also be updated separately.</>,
  },
  {
    title: "Can I install Alpha on my phone?",
    answer: <>Alpha OS targets Pixel 10a. Pixel 10 needs a different build. Check the <a href={releases}>latest installation notice</a> for availability and supported devices before you install.</>,
  },
  {
    title: "What stays on my device?",
    answer: <>The agent, its memory and its main conversation database run on the phone. Features that use cloud models, speech or connected accounts send the information needed to those services.</>,
  },
  {
    title: "Can Alpha send messages for me?",
    answer: <>Alpha can prepare a text or email for review. In the <DemoLink runtime={runtime} part="Replies">inbox demo</DemoLink>, you see the recipient and the reply before the Send step. The walkthrough uses sample data and never sends a real message.</>,
  },
  {
    title: "Can I build my own version?",
    answer: <>Yes. You can inspect the source, change the apps and build your own version. Start with the <a href={source}>Alpha repository</a> for the setup instructions and license.</>,
  },
];

function Questions({ runtime }: SiteProps) {
  return (
    <section id="faq" aria-labelledby="faq-heading" className={cn(s.page, s.faq)}>
      <h2 className={s.title} id="faq-heading">Questions <br /><em className="font-display">answered.</em></h2>
      <div className={s.questions}>
        {questions(runtime).map(({ title, answer }) => (
          <details key={title}>
            <summary className={focusRing}>{title}<Plus aria-hidden strokeWidth={1.65} /></summary>
            <p>{answer}</p>
          </details>
        ))}
      </div>
    </section>
  );
}

function Footer() {
  return (
    <footer className={cn(cinema, "bg-background text-foreground", s.footer)}>
      <div className={s.page}>
        <div className={s.signoff}>
          <Brand />
          <Button asChild size="lg" className={s.explore}>
            <a href={source}><GitHub />Get Alpha on GitHub<ArrowUpRight aria-hidden /></a>
          </Button>
        </div>
        <div className={s.byline}>
          <a className={focusRing} href="https://alphacompute.ai/">Built by Alpha Compute</a>
          <a className={focusRing} href="/media/credits.txt">Film credits</a>
          <a className={focusRing} href="#overview">Back to top <ArrowUp aria-hidden /></a>
        </div>
      </div>
    </footer>
  );
}

/** @model spec/site/index.md */
export function Site({ runtime }: SiteProps) {
  return (
    <div className={s.home} id="overview">
      <Header />
      <main>
        <Introduction runtime={runtime} />
        <Walkthrough runtime={runtime} />
        <Screening />
        <System />
        <Source />
        <Questions runtime={runtime} />
      </main>
      <Footer />
    </div>
  );
}

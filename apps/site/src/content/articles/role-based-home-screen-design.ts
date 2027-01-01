import type { Article } from "../model.ts";

export const article: Article = {
  slug: "role-based-home-screen-design",
  title: "Custom Android launcher design for one role, one job",
  description:
    "What usability research says about a custom Android launcher built around one role: task focus, touch target sizes, one-handed use and interruptions.",
  heading: "Designing a custom Android launcher around one role: what the research supports",
  lede: "A custom Android launcher built for one role works because it removes choices, enlarges what the worker touches most and keeps interruptions out of the way. Each of those decisions rests on published human factors findings, set out here.",
  published: "2026-12-30",
  solution: "device-experience-design",
  sections: [
    {
      heading: "Why a general-purpose home screen fits no job well",
      body: [
        "A standard phone home screen is a grid of everything the phone can do. A nurse, a driver or a warehouse picker needs a handful of those things, repeatedly, often while doing something else with their hands and attention. A custom Android launcher, the app that provides the home screen, can be designed around that handful. The case for doing so is an application of well-established usability research more than a matter of taste.",
        "Nielsen Norman Group's summary of mobile constraints is the starting point. A phone shows far less than a desktop screen, which raises the cost of every interaction and makes people rely on memory; attention on a phone is fragmented because the device travels with the user; and people generally work in a single window, so a task should be completable in one place. Its conclusion is to prioritise the essential and cut the rest [1].",
      ],
    },
    {
      heading: "Task focus and cognitive load",
      body: [
        "Cognitive load is the mental effort an interface demands, defined by Nielsen Norman Group as the amount of mental resources needed to operate a system. Its guidance for reducing that load has three parts: avoid visual clutter, build on mental models people already have, and offload work such as reading, remembering and deciding from the person to the system [2].",
        "A role-based home screen applies all three. It removes apps and settings the role never uses. It names things in the worker's vocabulary: the stop, the patient, the job. And it offloads decisions by showing the next task and its required information directly, with sensible defaults, so the worker does not have to open an app, find a record and recall what came before.",
        "This is where mobile UX for frontline workers departs from consumer design. A consumer home screen is built for choice across many apps. A work device is built for throughput and accuracy on a few known tasks, and every item on screen that does not serve those tasks is a cost.",
      ],
    },
    {
      heading: "Fitts's law and touch target sizes",
      body: [
        "Fitts's law states that the time to reach a target depends on its size and its distance: larger, closer targets are acquired faster and with fewer errors. The design consequences are to make frequent targets large, avoid crowding them, and put related controls close together [3].",
        "Published minimums give the law concrete numbers, and they are worth knowing precisely because they differ:",
        [
          "Nielsen Norman Group recommends touch targets of at least 1 cm by 1 cm in physical size, noting that average fingertips are 1.6 to 2 cm wide [4].",
          "Google's Android accessibility guidance recommends at least 48 by 48 dp, about 9 mm, with at least 8 dp between targets [5].",
          "WCAG 2.2 Success Criterion 2.5.8, at Level AA, sets a minimum of 24 by 24 CSS pixels with exceptions such as adequate spacing, and its enhanced counterpart 2.5.5 asks for 44 by 44 [6].",
          "Laboratory studies collected by the W3C's Mobile Accessibility Task Force repeatedly find performance improving up to about 20 mm, and for users with motor control disabilities up to 30 mm [7].",
        ],
        "The pattern is that the standards state floors, while measured performance keeps improving well above them. A general-purpose launcher cannot spend 20 mm on every icon. A role-based one, with four or five primary actions, can. That is the practical advantage of knowing the job in advance: screen area goes to the few controls that matter.",
      ],
    },
    {
      heading: "One hand, gloves and movement",
      body: [
        "Field conditions make targets harder to hit than a lab does. In Steven Hoober's observational study of 1,333 people using phones in public, 49% of those touching the screen held the phone in one hand, 36% cradled it, and 15% used two hands. People also changed grip often, and his advice is not to assume any single grip and to keep important functions out of hard-to-reach areas [8].",
        "WCAG's rationale for target size names the same groups a work device serves: people using a device one-handed, people with large fingers and people with limited fine motor control all benefit from larger targets [6].",
        "Gloves add to the problem. The published minimums assume a bare fingertip, so a team whose users wear gloves should treat them as a floor and test candidate layouts with the actual gloves, on the actual device, in the actual posture. The same holds for use while walking or in a vehicle cradle. For a role-based design this argues for primary actions in the lower, thumb-reachable part of the screen, generous spacing, and hardware buttons for the one or two actions that must work without looking.",
      ],
    },
    {
      heading: "Interruptions and resuming work",
      body: [
        "Interruptions carry a measurable cost. In a controlled study by Gloria Mark, Daniela Gudith and Ulrich Klocke, people completed interrupted tasks in less time with no loss of quality, but reported more stress, higher frustration, greater time pressure and more effort. The authors conclude that people compensate for interruptions by working faster, at a price [9].",
        "Phones interrupt by design, and frontline work is interrupted by its nature. Two responses follow. First, save state: Nielsen Norman Group advises that mobile apps let users resume a task without redoing work [1]. A role-based home screen can make the task in progress the first thing the worker sees on unlocking. Second, filter: only the notifications that belong to the job should reach the worker during it.",
        "Android gives an enterprise launcher the means to enforce this. In lock task mode, which a device policy controller enables on a managed device, users typically cannot see notifications, open apps that are not allowlisted, or return to a home screen that is not allowlisted. The mode is intended for kiosk apps and for launchers that present a set of apps, and from Android 9 the controller can selectively re-enable features such as the Home button, notifications and the status bar's system information [10].",
      ],
    },
    {
      heading: "A method for a role-based home screen",
      body: [
        [
          "Observe the role. List the tasks by frequency and by the cost of an error.",
          "Give the most frequent task the largest, closest target, and the next few the remaining primary positions.",
          "Show the current task's state on the home screen itself, so that resuming takes one glance.",
          "Remove or hide everything the role does not use, and decide which notifications may interrupt.",
          "Size targets above the published minimums, then test with real users, gloves and grips.",
          "Measure completion time and errors on the real tasks before and after, and revise.",
        ],
        "The last step matters most. The research gives defensible starting values. Only a trial with the people who do the job shows whether the design works for them.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha Enterprise Edition builds phones to order with a tailored Android-based OS whose home screen is designed around each role, alongside an on-device agent and integrations with the customer's systems. Alpha has not published usability studies of its own and claims no accessibility conformance; the design for a role is worked out and tested with the customer's users in a pilot. Bring one daily task to the team and that is where the design starts.",
      ],
    },
  ],
  sources: [
    {
      title: "Mobile User Experience: Limitations and Strengths",
      publisher: "Nielsen Norman Group",
      url: "https://www.nngroup.com/articles/mobile-ux/",
    },
    {
      title: "Minimize Cognitive Load to Maximize Usability",
      publisher: "Nielsen Norman Group",
      url: "https://www.nngroup.com/articles/minimize-cognitive-load/",
    },
    {
      title: "Fitts's Law and Its Applications in UX",
      publisher: "Nielsen Norman Group",
      url: "https://www.nngroup.com/articles/fitts-law/",
    },
    {
      title: "Touch Targets on Touchscreens",
      publisher: "Nielsen Norman Group",
      url: "https://www.nngroup.com/articles/touch-target-size/",
    },
    {
      title: "Touch target size",
      publisher: "Google, Android Accessibility Help",
      url: "https://support.google.com/accessibility/android/answer/7101858",
    },
    {
      title: "Understanding Success Criterion 2.5.8: Target Size (Minimum)",
      publisher: "W3C Web Accessibility Initiative",
      url: "https://www.w3.org/WAI/WCAG22/Understanding/target-size-minimum.html",
    },
    {
      title: "Summary of Research on Touch/Pointer Target Size",
      publisher: "W3C Mobile Accessibility Task Force",
      url: "https://www.w3.org/WAI/GL/mobile-a11y-tf/wiki/Summary_of_Research_on_Touch/Pointer_Target_Size",
    },
    {
      title: "How Do Users Really Hold Mobile Devices?",
      publisher: "UXmatters",
      url: "https://www.uxmatters.com/mt/archives/2013/02/how-do-users-really-hold-mobile-devices.php",
    },
    {
      title: "The Cost of Interrupted Work: More Speed and Stress",
      publisher: "Gloria Mark, University of California, Irvine",
      url: "https://ics.uci.edu/~gmark/chi08-mark.pdf",
    },
    {
      title: "Lock task mode",
      publisher: "Android Developers",
      url: "https://developer.android.com/work/dpc/dedicated-devices/lock-task-mode",
    },
  ],
};

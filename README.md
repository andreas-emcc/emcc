# emcc - Extensible Modular Command and Control

**A proof of concept command and control (and simulation) system.** Website: [www.emcc.dev](https://www.emcc.dev)

emcc is a web-based proof of concept of a military command and control (C2) system. It shows units, tactical graphics and tracks on a map that every user shares live, and it exchanges objects with other systems. Humans as architects set the goals and requirements. AI agents writes almost all of the code, the tests and the documentation.

> **emcc is a proof of concept.** It is not an operational system, it does not protect classified information, and it is not certified for any use. It is not affiliated with or endorsed by NATO, any armed force or any company.

![The emcc View workspace with a fictional exercise on Gotland: friendly and hostile units, a boundary, phase lines, axes of advance, an objective and a minefield](marketing/assets/screenshots/view-light.jpg)

*The real user interface of the M8 release, with a made-up exercise on Natural Earth's map of Gotland. Every unit, name and position is fictional.*

## What it does

- **A shared live picture.** A change made by one user reaches every other user's map at once. The server holds the master copy and checks every change against the user's permissions.
- **Symbols and tactical graphics.** APP-6 unit symbols, and tactical graphics such as boundaries, phase lines, axes of advance, objectives and minefields.
- **Layers with security labels.** Every layer and object carries a security label according to STANAG 4774.
- **Links to other systems.** Cursor on Target (CoT) in and out, AIS, ADS-B, GMTI (STANAG 4607), NATO Vector Graphics (NVG) and full motion video (STANAG 4609, in and out), each as a plugin.
- **A simulator** with routes, convoys, formations, sensors and events, sending its tracks out through the same links, and simulated cameras on its tracks, as on a UAV, whose video emcc draws from orthophotos and height data that you add, and sends as STANAG 4609. A full motion video stream have the possibility to view 3d objects based of other units in the simulation.
- **Polar maps and military grids:** Web Mercator, Arctic and Antarctic projections; DMS, decimal degrees, UTM/UPS and MGRS.
- **Terrain:** range and bearing, viewsheds and height maps from DTED height data that you add.
- **Works without internet.** The browser talks only to the emcc server, and Natural Earth maps ship with the server.

The server is Java 25 with a plain-Java core and a thin Spring Boot edge; the web client is TypeScript with OpenLayers. Everything beyond the core a plugin, built on a Java and a TypeScript plugin SDK.

## How it was built

emcc is a proof of concept: a passion project run with AI agents as the team. Each agent is a long-lived Claude Code session with one role (architect, plugin designer, core developer, one coder per plugin, integration tester, manager, reviewers, external services, user experience, writers and so on), its own written instructions and its own git worktree.

- Agents never talk to each other. Everything goes through files in git: handover notes, the status board and change requests.
- Every folder has ONE owner. A change in someone else's part needs a change request, and the owner decides.
- The owner approves every merge into `main`.

Where to read more:

| | |
|---|---|
| What the system must do | [requirements.md](requirements.md) |
| How it is built | [docs/architecture/overview.md](docs/architecture/overview.md) and the decision records in [docs/adr/](docs/adr/) |
| The user manual | [documents/manual/src/](documents/manual/src/01-00-product.md) |
| Building and testing | [tools/README.md](tools/README.md) |

The agents' setup and the project's working records are not in this repository. A later release adds the agents that another developer needs for plugin development.

## Status

emcc is developed using short sprints (1-2 weeks). The pace is high and there is still common with new functionality that requires rewriting of plugins that should be unrelated. The goal is to have a fixed SDK/API for plugins that is rarely changed, but right now new functionality may impose new requirements for plugins.

## Licence

emcc is licensed under the [Apache License 2.0](LICENSE). The third-party software and data in a release, with their licence texts, are listed in its `THIRD-PARTY-NOTICES.txt`. Map data: Made with Natural Earth (public domain).

Security: see [SECURITY.md](SECURITY.md).

## Future work

I have lots of ideas that are piled up in my own backlog. This is a few of them that will be implemented in future milestones.

- Visualization of weather based of Grib-files
- A scenario engine that will extends the simulation functionality by introducing the concept of injects and follow ups of the scenario progress
- Implementation of JISR-specifications from AEDP-17 and 18
- HLA implementation to be able to participate in a simulation federation
- WFS support
- Synchronization of data between emcc servers, aka clustering
- Storing and analysing historical data
- Load testing functionality (a ramp up generation mechanism for creating simulated data to send to external systems)
- Orbat-handling
- Holdings for units (nominal and actual)
- Implementation of Mavlink protocol for external applications to control simulated drones
- Built in XMPP chat supporting Stanag 4774 and 4778
- 3D view (mostly for the wow effect in demos...)
- Support for using a local LLM to control emcc and analyse data stored
- Support for forms based creation of XML-messages
- An interface that will allow external tools to control emcc as if they were operators. To be able to create large scale scenarion
- And more...

## Q and A

- Q: This looks really cool. Why should I pay for a real C2 system when this is free?
- A: Well, looks is not everything. emcc is still miles away from being fully functional and most of all it lacks validation. While verification is possible to do quite well with AI agents controled by humans with domain knowledge, validation is lacking. So still, the C2 applications from the big suppliers have more functions and is more tested.

- Q: You know, extensible and modular is basically the same thing... So why call it Extensible Modular Command and Control?
- A: Well, it is really really extensible... and modular... The aim is to make it so that plugins can change be 100% developed by third parties and that they can add functionality way beyond what is included in the base package

- Q: You seem to have put quite some work into this and it is released as open source. Are you expecting to make some money of this?
- A: Money was never the driver. It started as a passion project used as a vessel to learn more about how to use agentic coding.

- Q: I have an idea for a really good function that would suit emcc. How do I get that function into emcc?
- A: You basically have 3 options. 1. Do it yourself. The source code is open and there is a plugin framework that suits well for adding new functionality. 2. Send the idea to me. If it is something I feel would benefit emcc i may implement it. 3. If you send me the idea and I think it is not beneficial for emcc in a broader context, it will not be a prioritized task. In that case, a business deal can be made to have it implemented. Either only for you, or as a part of emcc on github. Look, there is a small chance for me to make money of this.

- Q: If I send you some non-public Nato specifications, can you implement a plugin only for me?
- A: DO NOT send me any documents or specifications that are classified in any way. That also includes documents with classification that is Nato Unclassified. I work only with unmarked or public documents for legal reasons.

- Q: We have some classified Nato specifications we want to have implemented in emcc, how do we do that?
- A: The only way is for you to do it yourself as an own plugin. Take a look at the plugin documentation and have a go at it

## Sources

No classified STANAGs or specifications were used to make emcc, and no document marked NATO UNCLASSIFIED: only unmarked or public documents. Most of them were downloaded from NATO's NSDD, the NATO Standardization Document Database, or from other publicly available sources.

import XCTest

/// The app on a simulator, driven like a person would. Each test starts from the demo data
/// (debug builds only: -gist-demo), optionally opening a screen with -gist-route.
final class GistUITests: XCTestCase {
    var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = false
    }

    @discardableResult
    func launch(_ route: String? = nil, tasks: Bool = false) -> XCUIApplication {
        app = XCUIApplication()
        app.launchArguments = ["-gist-demo"] + (tasks ? ["-gist-demo-tasks"] : []) + (route.map { ["-gist-route", $0] } ?? [])
        app.launch()
        return app
    }

    func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id] }

    func waitFor(_ e: XCUIElement, _ timeout: TimeInterval = 15, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(e.waitForExistence(timeout: timeout), "\(e) didn't appear", file: file, line: line)
    }

    /// Anything showing [text], as its label or value.
    func showing(_ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@ OR value CONTAINS %@", text, text)).firstMatch
    }

    /// Scrolls the current screen until [e] is on it.
    func scrollTo(_ e: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        // A cold simulator (the first test) can be slow to lay out what's below the fold.
        for _ in 0..<12 {
            if e.waitForExistence(timeout: 1) && e.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(e.exists && e.isHittable, "couldn't scroll to \(e)", file: file, line: line)
    }

    /// Taps [e] until [shows] appears: a cold, slow simulator can lose a tap. Only taps again
    /// while [e] is still there, so a tap that did land (and moved on) isn't repeated.
    func tap(_ e: XCUIElement, until shows: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<3 {
            if e.exists && e.isHittable { e.tap() }
            if shows.waitForExistence(timeout: 10) { return }
        }
        XCTAssertTrue(shows.exists, "\(shows) didn't appear after tapping \(e)", file: file, line: line)
    }

    /// Opens a card on a check-in's page (they open one at a time), unless it's open.
    func openSection(_ key: String, file: StaticString = #filePath, line: UInt = #line) {
        let h = element("section-header:\(key)")
        waitFor(h, file: file, line: line)
        if !h.isHittable { scrollTo(h, file: file, line: line) }
        // A cold simulator (the first test) can lose a tap: try again until it's open.
        for _ in 0..<3 where h.value as? String != "expanded" {
            h.tap()
            let open = NSPredicate(format: "value == %@", "expanded")
            if XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: open, object: h)], timeout: 5) == .completed { break }
        }
        XCTAssertEqual(h.value as? String, "expanded", "\(key) didn't open", file: file, line: line)
    }

    /// The page's Back button (not ☰ or the profile badge, which share the bar).
    func back() {
        app.navigationBars.buttons.matching(NSPredicate(format: "identifier != 'menu' AND identifier != 'profile-badge'"))
            .firstMatch.tap()
    }

    /// The start page's tab called [title].
    func tab(_ title: String) -> XCUIElement { app.segmentedControls["tabs"].buttons[title] }

    /// A menu item is where you are.
    func current(_ item: XCUIElement) -> Bool { (item.value as? String) == "Current" }

    // MARK: Start page

    func testStartPageShowsCheckins() {
        launch()
        waitFor(element("checkin-title:morning"))
        XCTAssertTrue(element("checkin-title:evening").exists)
        XCTAssertTrue(element("overall-score").exists)
    }

    func testCardsOpenOneAtATime() {
        launch()
        // All folded to start.
        waitFor(element("row:evening"))
        XCTAssertTrue(element("row:morning").exists)
        element("checkin-title:evening").tap()
        waitFor(element("card:evening"))
        // Opening another folds the first.
        element("checkin-title:morning").tap()
        waitFor(element("card:morning"))
        waitFor(element("row:evening"))
        // Tapping the card's body (not a button) folds it too.
        element("summary:morning").tap()
        waitFor(element("row:morning"))
    }

    func testTheTabsAndTheirSummaries() {
        launch(tasks: true)
        waitFor(element("overall-score"))
        XCTAssertTrue(element("checkin-title:morning").exists)
        XCTAssertFalse(element("checkin-title:shed").exists, "tasks aren't on the Check-ins tab")
        XCTAssertTrue(element("view-mode").exists, "View is always there")
        tab("Backlog").tap()
        waitFor(element("backlog-added-count"))
        waitFor(element("checkin-title:shed"))
        XCTAssertFalse(element("checkin-title:morning").exists)
        tab("Tasks").tap()
        waitFor(element("tasks-done-count"))
        waitFor(showing("No active tasks"))
        XCTAssertTrue(element("done-tasks").exists)
        XCTAssertTrue(app.buttons["menu"].firstMatch.exists, "☰, top left")
    }

    func testNotesAreTheLastTabAndACheckinCanPointToOne() {
        launch()
        let notes = tab("Notes")
        waitFor(notes)
        XCTAssertLessThan(tab("Check-ins").frame.minX, notes.frame.minX, "Notes is last")
        notes.tap()
        waitFor(element("notes-count"))
        element("add").tap()
        // A note's page: its details only.
        let name = element("checkin-name")
        waitFor(name)
        XCTAssertEqual(name.value as? String, "New note")
        XCTAssertFalse(element("section-header:schedule").exists, "never rings")
        XCTAssertFalse(element("time-commitment").exists)
        XCTAssertFalse(element("see-note").exists)
        name.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.5)).tap()
        name.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 12) + "Laundry rules")
        back()
        tab("Notes").tap()
        waitFor(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'checkin-title:'")).firstMatch)
        // The Morning check-in points to it.
        tab("Check-ins").tap()
        waitFor(element("checkin-title:morning"))
        element("checkin-title:morning").tap()
        let edit = element("edit:morning")
        scrollTo(edit)
        edit.tap()
        let pick = element("see-note")
        waitFor(pick)
        pick.tap()
        let choice = app.buttons["Laundry rules"].firstMatch
        waitFor(choice)
        choice.tap()
        back()
        tab("Check-ins").tap()
        waitFor(element("checkin-title:morning"))
        element("checkin-title:morning").tap()
        let see = element("see-note:morning")
        scrollTo(see)
        waitFor(see)
        see.tap()
        waitFor(element("description-text"))
        app.buttons["description-close"].firstMatch.tap()
    }

    func testACardsCommentsCanBeWrittenEditedAndDeleted() {
        launch()
        let title = element("checkin-title:morning")
        waitFor(title)
        title.tap()
        let open = element("comments:morning")
        scrollTo(open)
        XCTAssertEqual(open.label, "💬 Comment")
        tap(open, until: element("no-comments"))
        let box = element("comment-new")
        box.tap()
        box.typeText("Did it before coffee")
        app.buttons["comment-send"].firstMatch.tap()
        let text = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'comment-text:'")).firstMatch
        waitFor(text)
        XCTAssertEqual(text.label, "Did it before coffee")
        XCTAssertFalse(element("no-comments").exists)
        // Edit it.
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'comment-edit:'")).firstMatch.tap()
        let editor = app.textViews["comment-edit-text"].firstMatch
        waitFor(editor)
        // Below the text: the cursor goes to its end, so the deletes take it all.
        editor.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.9)).tap()
        editor.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 30) + "Did it after coffee")
        app.buttons["comment-save"].firstMatch.tap()
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Did it after coffee'")).firstMatch
            .waitForExistence(timeout: 10))
        // Delete it.
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'comment-delete:'")).firstMatch.tap()
        let confirm = app.buttons.matching(NSPredicate(format: "label == 'Delete' AND NOT (identifier BEGINSWITH 'comment-delete:')")).firstMatch
        waitFor(confirm)
        confirm.tap()
        waitFor(element("no-comments"))
    }

    func testACardSaysHowManyCommentsAndHowManyAreNew() {
        app = XCUIApplication()
        app.launchArguments = ["-gist-demo", "-gist-demo-comment"]
        app.launch()
        let title = element("checkin-title:morning")
        waitFor(title)
        title.tap()
        let open = element("comments:morning")
        scrollTo(open)
        XCTAssertEqual(open.label, "💬 1 · 1 new")
        tap(open, until: element("comment-text:jess1"))
        XCTAssertTrue(element("comment-by:jess1").label.hasPrefix("Jess · "))
        XCTAssertFalse(app.buttons["comment-edit:jess1"].exists, "only yours can be edited")
        back()
        // Home opens on its first tab, folded.
        tab("Check-ins").tap()
        waitFor(title)
        title.tap()
        let seen = element("comments:morning")
        scrollTo(seen)
        XCTAssertEqual(seen.label, "💬 1")
    }

    func testPlusOnTheBacklogMakesABacklogTaskAndDoingOneCompletesIt() {
        launch("tab:backlog", tasks: true)
        let add = element("add")
        waitFor(add)
        add.tap()
        let name = element("checkin-name")
        waitFor(name)
        XCTAssertEqual(name.value as? String, "New task")
        back()
        tab("Backlog").tap()
        // Do the shed task from its card: it moves to Done tasks.
        waitFor(element("checkin-title:shed"))
        element("checkin-title:shed").tap()
        let doIt = element("task-do:shed")
        waitFor(doIt)
        doIt.tap()
        let finish = element("finish")
        waitFor(finish)
        finish.tap()
        // Task done: a follow-up is offered; close it.
        let close = element("task-done-close")
        waitFor(close)
        close.tap()
        XCTAssertTrue(element("checkin-title:shed").waitForNonExistence(timeout: 10))
        tab("Tasks").tap()
        waitFor(element("done-tasks"))
        element("done-tasks").tap()
        waitFor(element("done-task:shed"))
        element("reopen:shed").tap()
        XCTAssertTrue(element("done-task:shed").waitForNonExistence(timeout: 10))
    }

    // MARK: Adding

    func testAddingFromTheLibrary() {
        launch()
        let add = element("add")
        waitFor(add)
        add.tap()
        let water = element("library:water")
        waitFor(water)
        water.tap()
        let name = element("checkin-name")
        waitFor(name)
        XCTAssertEqual(name.value as? String, "Water")
        back()
        waitFor(element("add"))
        // Back on the start page: on Tasks, its first tab.
        XCTAssertTrue(tab("Tasks").isSelected)
        tab("Check-ins").tap()
        var id = "none"
        for _ in 0..<20 where id == "none" {
            id = waterId()
            if id == "none" { Thread.sleep(forTimeInterval: 0.5) }
        }
        if id == "none" { print("GIST-DEBUG\n" + app.debugDescription) }
        waitFor(element("checkin-title:\(id)"))
    }

    /// The new check-in's id isn't known up front: find its title on the start page.
    func waterId() -> String {
        let titles = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'checkin-title:'"))
        for i in 0..<titles.count {
            let t = titles.element(boundBy: i)
            if t.label.hasPrefix("Water") { return String(t.identifier.dropFirst("checkin-title:".count)) }
        }
        return "none"
    }

    func testCreateYourOwn() {
        launch("library")
        let blank = element("library:blank")
        waitFor(blank)
        blank.tap()
        let name = element("checkin-name")
        waitFor(name)
        XCTAssertTrue((name.value as? String)?.hasPrefix("Check-in") == true)
    }

    // MARK: Running

    func testAnsweringQuestions() {
        launch("run:evening")
        let yes = element("q:sweetdrink:no")
        waitFor(yes)
        for (q, a) in [("sweetdrink", "no"), ("fastfood", "no"), ("sweets", "no"), ("veg", "yes"), ("homecooked", "yes")] {
            let b = element("q:\(q):\(a)")
            scrollTo(b)
            b.tap()
        }
        let submit = element("submit")
        scrollTo(submit)
        if !submit.isEnabled { print("GIST-DEBUG\n" + app.debugDescription) }
        XCTAssertTrue(submit.isEnabled, "every question is answered")
        submit.tap()
        // A test ring: done, back on the start page.
        waitFor(element("checkin-title:evening"))
    }

    func testSolvingMath() {
        launch("run:wake")
        let problem = element("math-problem")
        waitFor(problem)
        for _ in 0..<10 {
            guard problem.waitForExistence(timeout: 5), let answer = problem.value as? String else { break }
            let field = element("math-answer")
            field.tap()
            field.typeText(answer)
            element("math-check").tap()
        }
        waitFor(element("checkin-title:wake"))
    }

    func testAWrongAnswerGivesANewProblem() {
        launch("run:wake")
        let problem = element("math-problem")
        waitFor(problem)
        let answer = Int(problem.value as? String ?? "0") ?? 0
        let field = element("math-answer")
        field.tap()
        field.typeText(String(answer + 1))
        element("math-check").tap()
        waitFor(showing("Not quite"))
    }

    func testEndingATest() {
        launch("run:wake")
        let end = element("end-test")
        waitFor(end)
        end.tap()
        waitFor(element("checkin-title:wake"))
    }

    func testOpeningWithABackgroundAndCaption() {
        launch("run:stretch")
        waitFor(showing("Future you says thanks"))
        let start = element("start-checkin")
        waitFor(start)
        start.tap()
        // No steps: straight to dismissing it.
        waitFor(element("finish"))
    }

    // MARK: Editing

    func testSettingACaption() {
        launch("edit:wake")
        waitFor(element("checkin-name"))
        openSection("rings")
        let link = element("while-it-rings")
        scrollTo(link) // below the fold: the list only makes it when it's near
        link.tap()
        let caption = element("background-caption")
        waitFor(caption)
        caption.tap()
        caption.typeText("Up and at it")
        back()
        waitFor(link)
        XCTAssertFalse(link.label.contains("None"), "now has a caption: \(link.label)")
    }

    func testAddingAPlaceTrigger() {
        launch("edit:morning")
        openSection("schedule")
        let add = element("add-place-trigger")
        scrollTo(add) // below the fold: the list only makes it when it's near
        add.tap()
        let trigger = element("place-trigger:0")
        // The first test on a cold simulator can lose the tap: try again (an extra trigger
        // doesn't matter here).
        for _ in 0..<2 where !trigger.waitForExistence(timeout: 10) {
            if add.exists && add.isHittable { add.tap() } else { app.swipeDown() }
        }
        waitFor(trigger)
        trigger.tap()
        let coords = element("place-coordinates")
        waitFor(coords)
        coords.tap()
        coords.typeText("40.7128, -74.0060")
        app.buttons["Use"].tap()
        waitFor(showing("40.71280, -74.00600"))
        XCTAssertEqual(element("place-name").value as? String, "Place 1")
    }

    func testATimeOnlyAtAPlace() {
        launch("edit:morning")
        openSection("schedule")
        let whereLink = element("where:0")
        waitFor(whereLink)
        scrollTo(whereLink)
        whereLink.tap()
        let at = app.buttons["Only when I'm at a place"]
        waitFor(at)
        at.tap()
        let coords = element("place-coordinates")
        waitFor(coords)
        coords.tap()
        coords.typeText("51.5007 -0.1246")
        app.buttons["Use"].tap()
        waitFor(showing("51.50070, -0.12460"))
    }

    func testAddingARunTrigger() {
        launch("edit:wake")
        waitFor(element("checkin-name"))
        openSection("schedule")
        let add = element("add-run-trigger")
        scrollTo(add)
        add.tap()
        let trigger = element("run-trigger:0")
        scrollTo(trigger)
        XCTAssertTrue(trigger.label.contains("finish a run"), trigger.label)
        trigger.tap()
        let into = app.buttons["I've been running for…"]
        waitFor(into)
        into.tap()
        let minutes = element("run-minutes")
        // It may open below the fold, where the list hasn't made it yet.
        if !minutes.waitForExistence(timeout: 10) { scrollTo(minutes) }
        waitFor(minutes)
        back()
        waitFor(trigger)
        XCTAssertTrue(trigger.label.contains("into a run"), trigger.label)
    }

    func testMakingAVoiceCheckin() {
        launch("library")
        let blank = element("library:blank")
        waitFor(blank)
        blank.tap()
        waitFor(element("checkin-name"))
        openSection("steps")
        let commitment = element("commitment")
        scrollTo(commitment)
        commitment.tap()
        let voice = app.buttons["Voice"]
        waitFor(voice)
        voice.tap()
        let text = element("voice-text")
        scrollTo(text)
        text.tap()
        text.typeText("Halfway there")
        XCTAssertFalse(element("section-header:rings").exists, "a voice check-in doesn't ring")
        openSection("try")
        let play = element("test-voice")
        scrollTo(play)
    }

    // MARK: Backups

    func testExportChoices() {
        launch("backup")
        let export = element("export")
        waitFor(export)
        export.tap()
        waitFor(element("export-include:morning"))
        XCTAssertTrue(element("export-history:morning").exists, "history is offered for included check-ins")
        XCTAssertTrue(app.buttons["export-go"].firstMatch.isEnabled)
        app.buttons["export-all"].firstMatch.tap()
        XCTAssertFalse(app.buttons["export-go"].firstMatch.isEnabled, "nothing to export")
        app.buttons["Cancel"].tap()
    }

    // MARK: Tasks

    func testPickTodaysTasks() {
        launch("run:plan", tasks: true)
        let go = element("pick-go")
        waitFor(go)
        XCTAssertTrue(showing("Pick 2 tasks to do today").exists)
        XCTAssertFalse(go.isEnabled, "pick 2 first")
        element("pick:shed").tap()
        element("pick:milk").tap()
        XCTAssertTrue(go.isEnabled)
        XCTAssertEqual(go.label, "Done (test: nothing changes)")
        element("pick:call").tap()
        XCTAssertFalse(go.isEnabled, "one too many")
        element("pick:call").tap()
        go.tap()
        // A test ring: the steps are done and nothing changed.
        XCTAssertTrue(element("pick-go").waitForNonExistence(timeout: 10))
    }

    func testSectionsOpenOneAtATimeAndTheNewFields() {
        launch("edit:morning")
        let desc = element("checkin-description")
        waitFor(desc)
        desc.tap()
        desc.typeText("Before coffee")
        XCTAssertTrue(element("time-commitment").exists)
        XCTAssertFalse(element("add-time").exists, "Schedule is folded")
        openSection("schedule")
        waitFor(element("add-time"))
        XCTAssertFalse(element("checkin-description").exists, "Details folded")
        XCTAssertTrue(element("task-switch").exists)
        element("section-header:schedule").tap() // the open one: now everything's folded
        XCTAssertTrue(element("add-time").waitForNonExistence(timeout: 5))
        let delete = element("delete-checkin")
        scrollTo(delete)
        XCTAssertEqual(delete.label, "Delete")
    }

    func testTheDescriptionFullScreen() {
        launch("edit:morning")
        let full = element("description-full-screen")
        waitFor(full)
        full.tap()
        let text = element("description-text")
        waitFor(text)
        text.typeText("Line one\nLine two")
        // Cancel asks, then drops it.
        app.buttons["description-cancel"].firstMatch.tap()
        let drop = app.buttons["Drop them"].firstMatch
        waitFor(drop)
        drop.tap()
        XCTAssertTrue(text.waitForNonExistence(timeout: 5))
        XCTAssertFalse((element("checkin-description").value as? String ?? "").contains("Line one"))
        // Done keeps it.
        full.tap()
        waitFor(text)
        text.typeText("Line one\nLine two")
        app.buttons["description-done"].firstMatch.tap()
        XCTAssertTrue(text.waitForNonExistence(timeout: 5))
        // The page shows it once it's saved (it can take a moment on a slow simulator).
        let kept = expectation(for: NSPredicate(format: "value CONTAINS 'Line two'"), evaluatedWith: element("checkin-description"))
        wait(for: [kept], timeout: 10)
    }

    func testFinishingATaskOffersAFollowUp() {
        launch("tab:backlog", tasks: true)
        waitFor(element("checkin-title:shed"))
        element("checkin-title:shed").tap()
        let doIt = element("task-do:shed")
        waitFor(doIt)
        doIt.tap()
        let finish = element("finish")
        waitFor(finish)
        finish.tap()
        let today = element("follow-up:today")
        waitFor(today)
        XCTAssertTrue(element("task-done-title").exists)
        today.tap()
        // The follow-up's page opens, named so it's plain it's the new one.
        let name = element("checkin-name")
        waitFor(name)
        XCTAssertEqual(name.value as? String, "(Follow-Up) Organize shed")
        XCTAssertTrue(element("follows").exists)
    }

    // MARK: Connections and your devices

    /// Connections, from a fresh start, with a Gist folder in temporary storage.
    private func launchConnections(_ more: [String] = []) {
        app = XCUIApplication()
        app.launchArguments = ["-gist-demo", "-gist-sync-test"] + more + ["-gist-route", "connections"]
        app.launch()
        waitFor(app.buttons["new-connection"].firstMatch)
    }

    func testTheSetupLinkAsksForYourNameThenThisDevicesName() {
        launchConnections()
        let link = app.buttons["setup-link"].firstMatch
        waitFor(link)
        XCTAssertLessThan(link.frame.minY, app.buttons["new-connection"].firstMatch.frame.minY, "first on the page")
        if link.label.contains("Set your name") {
            link.tap()
            let myName = element("my-name")
            waitFor(myName)
            myName.tap()
            myName.typeText("Alex\n")
            back()
            waitFor(app.buttons["new-connection"].firstMatch)
        }
        if link.waitForExistence(timeout: 3) {
            XCTAssertTrue(link.label.contains("Name this device"), link.label)
            link.tap()
            let name = element("device-name")
            waitFor(name)
            name.tap()
            name.typeText("Test iPhone\n")
            back()
            waitFor(app.buttons["new-connection"].firstMatch)
        }
        XCTAssertTrue(app.buttons["setup-link"].firstMatch.waitForNonExistence(timeout: 5))
    }

    /// + New connection → [who] → [what] (the step-by-step dialogs).
    private func newConnection(_ who: String, _ what: String) {
        app.buttons["new-connection"].firstMatch.tap()
        let w = app.buttons[who].firstMatch
        waitFor(w)
        w.tap()
        let next = app.buttons[what].firstMatch
        waitFor(next)
        next.tap()
    }

    /// Types [code] on the Scan their code sheet.
    private func typeCode(_ code: String) {
        let field = element("invite-field")
        waitFor(field)
        field.tap()
        field.typeText(code)
        element("invite-next").tap()
    }

    func testADeviceCardSaysHowFarBehindItIs() {
        launchConnections(["-gist-tablet"])
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'device:'")).firstMatch
        waitFor(card)
        XCTAssertTrue(card.label.contains("Tablet"), card.label)
        XCTAssertNotNil(card.label.range(of: "\\d+ changes? behind · heard from (today|yesterday)", options: .regularExpression), card.label)
        card.tap()
        let status = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'device-status:'")).firstMatch
        waitFor(status)
        XCTAssertTrue(status.label.contains("behind"), status.label)
    }

    func testMyDeviceManuallyThenCancelTheCode() {
        launchConnections()
        waitFor(element("no-connections"))
        newConnection("It's my device", "Create the connection")
        let code = element("invite-code")
        waitFor(code)
        // 36 letters and digits in groups of 4.
        XCTAssertEqual((code.label as String).count, 44)
        XCTAssertTrue(element("invite-qr").exists)
        XCTAssertTrue(showing("Share My devices").exists)
        app.buttons["invite-cancel"].firstMatch.tap()
        XCTAssertTrue(code.waitForNonExistence(timeout: 5))
        waitFor(element("no-connections"))
    }

    func testAPersonManuallyThenCancelTheCode() {
        launchConnections()
        newConnection("Another person", "Create the connection")
        let who = app.alerts.textFields.firstMatch
        waitFor(who)
        who.typeText("Jess")
        app.alerts.buttons["Next"].firstMatch.tap()
        waitFor(element("invite-code"))
        XCTAssertTrue(showing("Share People/Jess").exists)
        app.buttons["Done"].firstMatch.tap()
        let card = showing("Waiting for Jess to join")
        waitFor(card)
        XCTAssertTrue(showing("Person · Manual · code open").exists)
        card.tap()
        let cancel = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'link-cancel:'")).firstMatch
        waitFor(cancel)
        cancel.tap()
        waitFor(showing("the code no longer works"))
        app.alerts.buttons["OK"].firstMatch.tap()
        waitFor(element("no-connections"))
    }

    func testAManualCodeWaitsForItsFolderBeforeAsking() {
        launchConnections()
        newConnection("Another person", "Connect to someone else's")
        // A real-looking code for a connection nobody has shared yet.
        typeCode("AFRQ-WFAP-R3IT-K5P3-TZPQ-CAQD-AQCQ-MBYI-BEFA")
        waitFor(showing("Its folder isn't here yet"))
        app.alerts.buttons["OK"].firstMatch.tap()
        waitFor(element("join-waiting"))
        XCTAssertFalse(element("confirm-who").exists, "not asked before its folder's here")
    }

    func testAManualCodeIsConfirmedWhenItsFolderArrivesAndNoWithdrawsIt() {
        // Alex invited (manually) in a folder that's here as People/Alex, with a preview.
        launchConnections(["-gist-invite-alex"])
        let planted = element("debug-invite-code")
        waitFor(planted)
        let code = planted.label
        newConnection("Another person", "Connect to someone else's")
        typeCode(code)
        let who = element("confirm-who")
        waitFor(who)
        XCTAssertEqual(who.label, "Alex")
        XCTAssertEqual(element("confirm-device").label, "On Alex's phone")
        XCTAssertEqual(element("confirm-how").label, "Manual connection")
        XCTAssertTrue(element("confirm-control").label.contains("Read-only both ways"))
        app.buttons["confirm-no"].firstMatch.tap()
        waitFor(showing("Nothing was saved"))
        app.alerts.buttons["OK"].firstMatch.tap()
        XCTAssertFalse(element("join-waiting").exists)
        waitFor(element("no-connections"))
    }

    func testAManualCodeConnectsOnAYes() {
        launchConnections(["-gist-invite-alex"])
        let planted = element("debug-invite-code")
        waitFor(planted)
        let code = planted.label
        newConnection("Another person", "Connect to someone else's")
        typeCode(code)
        waitFor(element("confirm-who"))
        app.buttons["confirm-yes"].firstMatch.tap()
        waitFor(showing("Connected with Alex"))
        app.alerts.buttons["OK"].firstMatch.tap()
        waitFor(showing("Person · Manual"))
    }

    func testMyDeviceAutomaticallyShowsOnlyAQRCode() {
        launchConnections(["-gist-auto-test"])
        newConnection("It's my device", "Create the connection")
        let auto = app.buttons["Automatic connection"].firstMatch
        waitFor(auto)
        auto.tap()
        // Syncthing starts inside Gist, then the code: a QR code only (it holds more than a typed code would).
        let qr = element("invite-qr")
        waitFor(qr, 90)
        XCTAssertFalse(element("invite-code").exists)
        XCTAssertTrue(showing("Keep Gist open on both").exists)
        app.buttons["invite-cancel"].firstMatch.tap()
        XCTAssertTrue(qr.waitForNonExistence(timeout: 10))
        waitFor(element("no-connections"))
    }

    func testAPersonAutomaticallyShowsTheirCard() {
        launchConnections(["-gist-auto-test"])
        newConnection("Another person", "Create the connection")
        let who = app.alerts.textFields.firstMatch
        waitFor(who)
        who.typeText("Jess")
        app.alerts.buttons["Next"].firstMatch.tap()
        let auto = app.buttons["Automatic connection"].firstMatch
        waitFor(auto)
        auto.tap()
        waitFor(element("invite-qr"), 90)
        app.buttons["Done"].firstMatch.tap()
        waitFor(showing("Waiting for Jess to join"))
        XCTAssertTrue(showing("Person · Automatic · code open").exists)
    }

    func testAboutHasWhatAndroidsHas() {
        launch("about")
        waitFor(element("about-version"))
        XCTAssertTrue(element("about-privacy").exists)
        let donate = element("donate")
        scrollTo(donate)
        let license = element("license-notice")
        scrollTo(license)
        XCTAssertTrue(license.label.contains("ABSOLUTELY NO WARRANTY"))
        let syncthing = element("syncthing-notice")
        scrollTo(syncthing)
        XCTAssertTrue(syncthing.label.contains("Mozilla Public License 2.0"))
    }

    func testBackupOffersTheResultsSpreadsheet() {
        launch("backup")
        waitFor(element("export"))
        let csv = element("export-csv")
        scrollTo(csv)
        XCTAssertTrue(csv.isEnabled)
    }

    // MARK: Profiles

    func testTheBadgeShowsTheProfileOnEveryPage() {
        launch()
        let badge = app.buttons["profile-badge"].firstMatch
        waitFor(badge)
        XCTAssertEqual(badge.value as? String, "P")
        launch("settings")
        waitFor(app.buttons["profile-badge"].firstMatch)
        waitFor(app.navigationBars["Settings"].firstMatch)
        XCTAssertEqual(element("settings-profile-name").label, "Personal")
        // The badge opens the profile's page: its name and your name; the first profile can't be deleted.
        app.buttons["profile-badge"].firstMatch.tap()
        waitFor(element("this-profile-name"))
        XCTAssertEqual(element("this-profile-name").label, "Personal")
        waitFor(element("my-name"))
        let none = element("delete-profile-none")
        scrollTo(none)
        XCTAssertFalse(app.buttons["delete-profile"].exists)
    }

    func testSettingsHaveThisProfileThenThisDevice() {
        launch("settings")
        waitFor(element("appearance"))
        // The profile row opens its page.
        app.buttons["settings-profile"].firstMatch.tap()
        waitFor(element("this-profile-name"))
        back()
        // Then This device.
        let ring = element("ring-here")
        scrollTo(ring)
        waitFor(element("device-name"))
    }

    func testANewProfileStartsEmptyAndSwitchingBackShowsYours() {
        launch()
        waitFor(element("checkin-title:morning"))
        app.buttons["menu"].firstMatch.tap()
        let add = app.buttons["drawer-new-profile"].firstMatch
        waitFor(add)
        add.tap()
        let name = app.alerts.textFields.firstMatch
        waitFor(name)
        name.typeText("Work")
        app.alerts.buttons["Create"].firstMatch.tap()
        // Work: its own, empty list.
        let badge = app.buttons["profile-badge"].firstMatch
        let switched = NSPredicate(format: "value == %@", "W")
        expectation(for: switched, evaluatedWith: badge)
        waitForExpectations(timeout: 15)
        XCTAssertFalse(element("checkin-title:morning").exists)
        // Back to Personal (the menu's rail): everything's there.
        app.buttons["menu"].firstMatch.tap()
        let personal = app.buttons["drawer-profile:default"].firstMatch
        waitFor(personal)
        personal.tap()
        waitFor(tab("Check-ins"))
        tab("Check-ins").tap()
        waitFor(element("checkin-title:morning"))
        XCTAssertEqual(app.buttons["profile-badge"].firstMatch.value as? String, "P")
        // Over to Work again, and delete it from its page: back to Personal, Work gone.
        app.buttons["menu"].firstMatch.tap()
        let work = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'drawer-profile:' AND NOT (identifier == 'drawer-profile:default')")).firstMatch
        waitFor(work)
        work.tap()
        expectation(for: switched, evaluatedWith: app.buttons["profile-badge"].firstMatch)
        waitForExpectations(timeout: 15)
        app.buttons["profile-badge"].firstMatch.tap()
        let delete = app.buttons["delete-profile"].firstMatch
        scrollTo(delete)
        delete.tap()
        let ok = app.buttons["delete-profile-ok"].firstMatch
        waitFor(ok)
        ok.tap()
        let personalAgain = NSPredicate(format: "value == %@", "P")
        expectation(for: personalAgain, evaluatedWith: app.buttons["profile-badge"].firstMatch)
        waitForExpectations(timeout: 15)
        app.buttons["menu"].firstMatch.tap()
        waitFor(app.buttons["drawer-profile:default"].firstMatch)
        XCTAssertFalse(work.exists, "Work is gone")
    }

    // MARK: Menu

    func testTheMenuOpensItsPagesAndShowsWhereYouAre() {
        launch()
        waitFor(element("checkin-title:morning"))
        app.buttons["menu"].firstMatch.tap()
        let checkins = app.buttons["nav:checkins"].firstMatch
        waitFor(checkins)
        XCTAssertTrue(current(checkins), "you're on Home's Check-ins tab")
        XCTAssertFalse(current(app.buttons["nav:tasks"].firstMatch))
        XCTAssertEqual(element("drawer-profile-name").label, "Personal")
        app.buttons["nav:settings"].firstMatch.tap()
        waitFor(element("appearance"))
        // From Settings to Backup: the menu's pages, one at a time.
        app.buttons["menu"].firstMatch.tap()
        let settings = app.buttons["nav:settings"].firstMatch
        waitFor(settings)
        XCTAssertTrue(current(settings))
        app.buttons["menu"].firstMatch.tap()
        app.buttons["nav:backup"].firstMatch.tap()
        waitFor(element("export"))
        app.buttons["menu"].firstMatch.tap()
        app.buttons["nav:about"].firstMatch.tap()
        waitFor(element("about-version"))
        // ✕ closes it; a tab goes back to the start page, on that tab.
        app.buttons["menu"].firstMatch.tap()
        let close = app.buttons["drawer-close"].firstMatch
        waitFor(close)
        close.tap()
        XCTAssertTrue(app.buttons["nav:tasks"].firstMatch.waitForNonExistence(timeout: 5))
        app.buttons["menu"].firstMatch.tap()
        app.buttons["nav:notes"].firstMatch.tap()
        waitFor(tab("Notes"))
        XCTAssertTrue(tab("Notes").isSelected, "the menu's Notes opens the Notes tab")
        app.buttons["menu"].firstMatch.tap()
        let notes = app.buttons["nav:notes"].firstMatch
        waitFor(notes)
        XCTAssertTrue(current(notes))
        app.buttons["nav:checkins"].firstMatch.tap()
        waitFor(element("checkin-title:morning"))
        XCTAssertTrue(tab("Check-ins").isSelected)
    }

    func testSevenTapsOnAboutsTitlePutDiagnosticsInTheMenu() {
        launch("about")
        let title = element("about-header")
        waitFor(title)
        app.buttons["menu"].firstMatch.tap()
        XCTAssertFalse(app.buttons["nav:diagnostics"].exists)
        app.buttons["nav:about"].firstMatch.tap() // just closes the menu
        for _ in 0..<6 { title.tap() }
        waitFor(element("developer-hint"))
        XCTAssertFalse(app.buttons["nav:diagnostics"].exists)
        title.tap()
        app.buttons["menu"].firstMatch.tap()
        let nav = app.buttons["nav:diagnostics"].firstMatch
        waitFor(nav)
        nav.tap()
        // Its numbers, filled in every second.
        waitFor(app.staticTexts.matching(NSPredicate(format: "label CONTAINS '% of'")).firstMatch)
        waitFor(app.staticTexts.matching(NSPredicate(format: "label CONTAINS ' MB'")).firstMatch)
        let off = app.buttons["developer-off"].firstMatch
        scrollTo(off)
        off.tap()
        XCTAssertTrue(off.waitForNonExistence(timeout: 5))
        app.buttons["menu"].firstMatch.tap()
        waitFor(app.buttons["nav:tasks"].firstMatch)
        XCTAssertFalse(app.buttons["nav:diagnostics"].exists)
    }

    func testTheTabsAreTasksBacklogCheckinsAndLeavingHomeFoldsEverything() {
        launch(tasks: true)
        let tabs = app.segmentedControls["tabs"].buttons
        waitFor(tabs["Tasks"])
        XCTAssertLessThan(tabs["Tasks"].frame.minX, tabs["Backlog"].frame.minX)
        XCTAssertLessThan(tabs["Backlog"].frame.minX, tabs["Check-ins"].frame.minX)
        // A card open on Check-ins; to a page and back: Tasks, nothing open.
        element("checkin-title:morning").tap()
        waitFor(element("edit:morning"))
        app.buttons["menu"].firstMatch.tap()
        app.buttons["nav:connections"].firstMatch.tap()
        waitFor(element("new-connection"))
        app.buttons["menu"].firstMatch.tap()
        app.buttons["nav:tasks"].firstMatch.tap()
        waitFor(element("tasks-done-count"))
        XCTAssertTrue(tabs["Tasks"].isSelected)
        tab("Check-ins").tap()
        waitFor(element("checkin-title:morning"))
        XCTAssertFalse(element("edit:morning").exists, "folded")
    }

    func testTheMenuIsOnPagesOverTheStartPage() {
        launch("edit:morning")
        waitFor(app.buttons["menu"].firstMatch)
        app.buttons["menu"].firstMatch.tap()
        let home = app.buttons["nav:tasks"].firstMatch
        waitFor(home)
        XCTAssertFalse(current(home), "a check-in's page isn't one of the menu's")
    }

    func testANewProfileFromTheMenusRail() {
        launch()
        app.buttons["menu"].firstMatch.tap()
        let plus = app.buttons["drawer-new-profile"].firstMatch
        waitFor(plus)
        plus.tap()
        let name = app.alerts.textFields.firstMatch
        waitFor(name)
        name.typeText("Work")
        app.alerts.buttons["Create"].firstMatch.tap()
        let badge = app.buttons["profile-badge"].firstMatch
        expectation(for: NSPredicate(format: "value == %@", "W"), evaluatedWith: badge)
        waitForExpectations(timeout: 15)
    }

    // MARK: Ring in and Ring again

    func testRingInAddsATimeThatRingsOnce() {
        launch("edit:morning")
        openSection("schedule")
        let ringIn = element("ring-in")
        scrollTo(ringIn)
        ringIn.tap()
        let thirty = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "In 30 min")).firstMatch
        waitFor(thirty)
        thirty.tap()
        waitFor(showing("Rings in 30 min"))
        app.alerts.buttons["OK"].firstMatch.tap()
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US")
        f.dateFormat = "EEE, MMM d"
        waitFor(showing("on " + f.string(from: Date().addingTimeInterval(30 * 60 + 30))))
    }

    func testAfterAOneOffRingItOffersToRingAgain() {
        launch("again:stretch")
        let start = element("start-checkin")
        waitFor(start)
        start.tap()
        let finish = element("finish")
        waitFor(finish)
        finish.tap()
        waitFor(element("again-title"))
        let again = app.buttons["again:30"].firstMatch
        waitFor(again)
        again.tap()
        waitFor(showing("Rings in 30 min"))
    }

    // MARK: Syncthing (experiment)

    /// Syncthing starts inside Gist and its API answers: it reads its device ID back.
    func testSyncthingStartsAndShowsItsDeviceID() {
        launch("syncthing")
        let start = app.buttons["syncthing-start"].firstMatch
        waitFor(start)
        XCTAssertFalse(element("syncthing-unavailable").exists, "CI's builds include Syncthing")
        XCTAssertTrue(showing("v2.").exists, "the Syncthing release built in")
        start.tap()
        let id = element("syncthing-device-id")
        waitFor(id, 90)
        // 8 groups of 7 letters and digits.
        XCTAssertEqual(id.label.count, 63)
        XCTAssertEqual(id.label.split(separator: "-").count, 8)
        let took = element("syncthing-start-time")
        waitFor(took)
        // For ios/SYNCTHING.md: how long it took, and Gist's memory, on CI's simulator.
        print("GIST-MEASURE " + app.staticTexts.matching(NSPredicate(format: "label ENDSWITH ' s' OR label ENDSWITH ' MB'"))
            .allElementsBoundByIndex.map(\.label).joined(separator: " | "))
        app.buttons["syncthing-stop"].firstMatch.tap()
        waitFor(app.buttons["syncthing-start"].firstMatch, 30)
    }
}

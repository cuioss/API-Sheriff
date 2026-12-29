/*
 * Copyright © 2025-present CUI-OpenSource-Software (info@cuioss.de)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package de.cuioss.sheriff.gateway.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;


import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget.CodeUnitCallTarget;
import com.tngtech.archunit.core.domain.AccessTarget.ConstructorCallTarget;
import com.tngtech.archunit.core.domain.AccessTarget.MethodCallTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvent;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Standing guard against reintroducing a <strong>bare ephemeral wildcard bind</strong> in this
 * module's test tree.
 * <p>
 * The exposure this closes was measured, not guessed. A fixture that binds with the single-argument
 * {@code listen(0)} overload gets the <em>dual-stack wildcard</em>, while the client in that same
 * fixture dials {@code 127.0.0.1}. Netty sets {@code SO_REUSEADDR}, macOS then lets that wildcard
 * bind coexist with an ephemeral port another process already holds as a
 * {@code 127.0.0.1}-specific listener, and BSD most-specific-match routes the fixture's own request
 * to that other process — which accepts it and never answers. The evidence, its four controls and
 * the measured collision rate are written up in
 * {@code doc/development/build-gate-discipline.adoc}.
 * <p>
 * <strong>The rule keys on the overload signature, never on the port literal.</strong> ArchUnit
 * reads bytecode and cannot see that the argument is {@code 0}. It can see which overload was
 * called, and that is enough: the bare single-int forms bind the wildcard whatever the port, and
 * their host-bound siblings do not. Both spellings are banned together —
 * {@link ServerSocket#ServerSocket(int)} and the single-int {@code listen(int)} overload — because
 * a guard against one leaves the other free to reintroduce the identical bind under a different
 * name.
 * <p>
 * <strong>What the bytecode rule cannot see, and what covers it.</strong> Keying on the signature
 * buys precision at a stated cost: {@code listen(0, "0.0.0.0")} and
 * {@code listen(0, LoopbackHost.ADDRESS)} are <em>the same call target</em> — same name, same
 * parameter types — so the rule accepts both, and the first rebuilds the wildcard bind this guard
 * exists to refuse. The discriminator is the argument's text, which lives in the source rather than
 * the bytecode. {@link WildcardHostLiteralSweep} covers exactly that gap with a source sweep, and
 * carries its own matched controls. Neither half is sufficient alone: the rule reaches call shapes
 * a text scan would misread, and the sweep reaches literals the rule is blind to. This limit is
 * recorded rather than left implicit so a green rule is not read as more than it proves.
 * <p>
 * <strong>Enumeration limit.</strong> The two banned signatures are the two this tree has used, not
 * every way to bind the wildcard. Not banned, and bound to the wildcard address all the same:
 * {@code ServerSocket(int, int)}, a {@code ServerSocket} bound later through {@code bind} with a
 * port-only {@code InetSocketAddress}, the Vert.x {@code listen()} and {@code listen(Handler)} overloads
 * that take their port from the options, {@code listen(SocketAddress)} with a wildcard address, and an
 * NIO {@code ServerSocketChannel}. No test binds through one of them today; one that does is not
 * reported by this rule.
 * <p>
 * <strong>Scope: the test tree only.</strong> Production binds configured ports rather than
 * ephemeral ones, and {@code SniFrontListener.start()} binds through the host-bound
 * {@code netServer.listen(publicPort, host)} overload, where the delegating six-argument constructor
 * that {@code TlsEdgeProducer} uses supplies the Vert.x wildcard default host deliberately. Selecting
 * production would make this guard demand a change that would break the gateway.
 * {@link MatchedControls#productionWildcardBinderIsOutOfScope()} pins that exclusion so it cannot
 * erode silently.
 * <p>
 * <strong>Carve-out 1 — the specimen package.</strong>
 * {@code de.cuioss.sheriff.gateway.arch.specimen} is excluded from the guarded selection because it
 * holds the controls themselves, one of which violates the rule on purpose. Without the exclusion
 * the negative control would fail the main rule and the guard could never be green.
 * <p>
 * <strong>Carve-out 2 — four named sites in {@code de.cuioss.sheriff.gateway.tls.TlsEdgeProducerTest}.</strong>
 * The exemption is per site, not per class: {@link #WILDCARD_SITE_EXEMPTIONS} names exactly four
 * code units, and each is permitted exactly one thing — constructing the bare
 * {@link ServerSocket#ServerSocket(int)}, once. A bare {@code listen(int)} is never exempt, and every other
 * code unit of {@code TlsEdgeProducerTest} and its {@code @Nested} classes is guarded like any other
 * fixture, so a new bare bind added anywhere else in that class fails the rule. The four are:
 * <ul>
 * <li>the three collision holders — {@code PassthroughConfigured#failsWhenThePublicPortIsHeld()},
 * {@code PassthroughUnconfigured#noFrontListenerWhenPassthroughEmpty()} and
 * {@code PassthroughUnconfigured#skipsUnresolvedAlias()} — which occupy a port precisely so that
 * production's <em>wildcard</em> bind is refused;</li>
 * <li>{@code isFreeForWildcardBind(int)}, the re-probe that tests a candidate port against the bind
 * scope production will use.</li>
 * </ul>
 * <p>
 * <strong>Each entry is keyed by signature, not by name.</strong> {@link #codeUnitOf(JavaAccess)}
 * renders a site as {@code owner#method(parameterTypes)}, so the four keys above carry their empty
 * or {@code (int)} parameter lists and every overload is a key of its own. A name-only key would
 * make "per site" untrue in one specific way: the bare bind could be <em>moved</em> into a same-named
 * overload of an exempt method and stay exempt, with the exact-set control still seeing four strings
 * and the count still at four, so a wildcard bind would sit in a code unit nobody justified. No such
 * overload exists among the four today; keying on the signature is what keeps it that way.
 * <p>
 * <strong>Why the carve-out cannot be removed entirely.</strong> Production's front listener binds
 * the Vert.x wildcard default host. A holder narrowed to loopback leaves the wildcard free, so the
 * producer's bind succeeds on macOS and the control silently stops controlling — while staying green
 * on Linux CI, the exact platform-divergent failure class this guard exists to remove. The re-probe
 * has the same constraint from the other side: probing loopback alone answers a narrower question
 * than the bind it predicts, so a port held on another interface would be reported free and then
 * fail the producer's bind. None of the four sockets is ever dialled, so none carries the stall
 * exposure. The allocation socket in {@code freePort()} is not among them: it is loopback-bound like
 * every other ephemeral listener here. The per-site justification is also recorded in place, at each
 * site and in the {@code freePort()} Javadoc.
 * <p>
 * {@link MatchedControls#wildcardExemptionsAreExactlyTheBareBindSites()} pins the list and the count:
 * a stale entry, a new unexempted wildcard site in that class, a second bare bind inside one of the
 * four exempt code units, and — since the key carries the signature — a bind moved into a same-named
 * overload of an exempt method all fail it, so the exemption cannot rot or widen silently in any
 * direction.
 * <p>
 * This is a plain JUnit 5 test (no ArchUnit {@code @AnalyzeClasses} runner) so it runs in both
 * {@code test} and {@code verify -Ppre-commit}, wiring the guard into the quality gate — the same
 * arrangement {@link NoStoredOptionalArchTest} uses.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@Tag("isolated-fork")
class LoopbackEphemeralBindArchTest {

    private static final String BASE_PACKAGE = "de.cuioss.sheriff.gateway";
    private static final String SPECIMEN_PACKAGE = "de.cuioss.sheriff.gateway.arch.specimen";
    private static final String WILDCARD_SPECIMEN = SPECIMEN_PACKAGE + ".WildcardEphemeralBindSpecimen";
    private static final String LOOPBACK_SPECIMEN = SPECIMEN_PACKAGE + ".LoopbackEphemeralBindSpecimen";

    /** The only fixture holding per-site exemptions; the three collision holders live in its nested classes. */
    private static final String TLS_EDGE_PRODUCER_TEST = "de.cuioss.sheriff.gateway.tls.TlsEdgeProducerTest";

    /**
     * The four code units, as {@code owner#method(parameterTypes)}, whose bare
     * {@link ServerSocket#ServerSocket(int)} construction is permitted. Nothing else is exempt: not
     * the rest of their classes, not a bare {@code listen(int)} in these same code units, and — because
     * the key carries the signature — not a same-named overload of any of the four. The reason each
     * must stay wildcard-bound is in the class Javadoc ("Carve-out 2") and at each site.
     * <p>
     * These strings are compared against {@link #codeUnitOf(JavaAccess)}'s rendering verbatim, so the
     * parameter lists here must be exactly what ArchUnit's {@code JavaClass#getName()} produces for the
     * origin's raw parameter types. {@link MatchedControls#wildcardExemptionsAreExactlyTheBareBindSites()}
     * is what proves the two sides still agree: a spelling that drifts exempts nothing, and the main
     * rule then reports all four sites.
     */
    private static final Set<String> WILDCARD_SITE_EXEMPTIONS = Set.of(
            TLS_EDGE_PRODUCER_TEST + "$PassthroughConfigured#failsWhenThePublicPortIsHeld()",
            TLS_EDGE_PRODUCER_TEST + "$PassthroughUnconfigured#noFrontListenerWhenPassthroughEmpty()",
            TLS_EDGE_PRODUCER_TEST + "$PassthroughUnconfigured#skipsUnresolvedAlias()",
            TLS_EDGE_PRODUCER_TEST + "#isFreeForWildcardBind(int)");

    /**
     * Production's deliberate wildcard binder, which this guard must never select. It binds through
     * {@code listen(publicPort, host)}; the wildcard comes from the delegating constructor's
     * {@code NetServerOptions.DEFAULT_HOST} default rather than from the call shape.
     */
    private static final String PRODUCTION_WILDCARD_BINDER = "de.cuioss.sheriff.gateway.tls.SniFrontListener";

    private static final String LISTEN = "listen";

    /** Where this module's test sources live, relative to the module directory Surefire runs in. */
    private static final Path TEST_SOURCE_ROOT = Path.of("src", "test", "java");

    /**
     * The wrapped specimen's call, required to still contain a newline inside its argument list.
     * Exists because the count assertion cannot see layout: joining that call onto one line leaves
     * the violation count unchanged, so only a shape-specific check can tell that the multi-line
     * coverage is still being exercised.
     * <p>
     * Horizontal whitespace and the line break are matched separately — {@code [ \\t]*+} then
     * {@code \\R} — rather than as {@code \\s*\\n\\s*}. {@code \\s} matches the newline too, so that
     * spelling leaves the engine several ways to divide the same text and backtracks over each; the
     * classes here cannot overlap, so there is nothing to backtrack. Reported by Sonar
     * ({@code java:S8786}), the same rule that caught the sweep pattern earlier on this branch.
     */
    private static final Pattern WRAPPED_WILDCARD_CALL = Pattern.compile(
            "listen\\([ \\t]*+\\R[ \\t]*+0,[ \\t]*+\\R[ \\t]*+\"0\\.0\\.0\\.0\"\\)");

    /**
     * Whitespace or a Java comment, as may appear between the selector dot and {@code listen}.
     * <p>
     * {@code server./* c *&#47;listen(0, "0.0.0.0")} is legal Java and slips a whitespace-only
     * separator, while the bytecode rule accepts it for the usual reason — so the bypass would sit
     * open in both halves of the guard. The block-comment branch is written
     * {@code [^*]|\*(?!/)} so it consumes a comment without backtracking, and the alternatives
     * cannot overlap (a comment starts with {@code /}, whitespace never does).
     * <p>
     * <strong>Residual limit, stated rather than implied.</strong> This tolerates a comment in the
     * ONE position reported. A comment inside the argument list is still out of reach: closing that
     * needs a Java lexer, which is a disproportionate amount of machinery for a guard whose primary
     * half is the bytecode rule. Reported by CodeRabbit on PR #255.
     */
    private static final String SEPARATOR = "(?:[ \\t\\r\\n]|/\\*(?:[^*]|\\*(?!/))*+\\*/|//[^\\n]*+\\n)*+";

    /**
     * A wildcard host literal anywhere in a guarded source, independent of where it is used.
     *
     * <p>Closes the indirection the call-site pattern cannot see: a fixture that writes
     * {@code private static final String WILDCARD_HOST = "0.0.0.0";} and then
     * {@code listen(0, WILDCARD_HOST)} passes both halves of the guard — the bytecode rule because
     * the target is still {@code listen(int, String)}, and the call-site sweep because no literal
     * appears at the call. Resolving the constant would need data-flow analysis; refusing the
     * literal outright does not, and a fixture that must bind loopback has no legitimate use for
     * one. Verified against the tree at the time of writing: zero guarded sources contained either
     * literal, so this starts from a clean base rather than grandfathering exceptions.
     * <p>
     * <strong>The empty host is deliberately absent here.</strong> {@code ""} binds every interface
     * too, but it is ubiquitous in ordinary code, so a tree-wide sweep for it would be noise rather
     * than a guard. It stays covered at the call site only, and that asymmetry is stated rather than
     * left for someone to infer from the pattern. Reported by CodeRabbit on PR #255.
     */
    private static final Pattern WILDCARD_HOST_LITERAL = Pattern.compile("\"(?:0\\.0\\.0\\.0|::)\"");

    /**
     * Finds the opening parenthesis of a {@code listen(} call, tolerating whitespace and comments
     * around the selector. Only locates the call — {@link #listenHostArguments} walks the arguments.
     */
    private static final Pattern LISTEN_SELECTOR =
            Pattern.compile("\\." + SEPARATOR + "listen" + SEPARATOR + "\\(");

    /**
     * The only host argument a guarded fixture may pass to {@code listen(port, host)}.
     *
     * <p>An allow-list, not a deny-list, and the inversion is the point. Refusing known-bad
     * spellings meant chasing each new way of hiding one — a wrapped line, a variable port, a
     * nested call, a spaced selector, a comment, a constant, and finally
     * {@code "0.0." + "0.0"}, which evaluates to the wildcard while matching no literal. Requiring
     * the one approved expression ends the chase: anything that is not it fails, whatever it
     * evaluates to and however it is written.
     *
     * <p>Verified before inverting: all 22 host arguments in the guarded fixtures were already
     * exactly this, so the allow-list starts with no exceptions to grandfather. A fixture that
     * genuinely needs a different host needs a deliberate, recorded exemption rather than a wider
     * allow-list. Reported by CodeRabbit on PR #255.
     */
    private static final String APPROVED_HOST = "LoopbackHost.ADDRESS";

    /**
     * Matches a {@code listen(<port>, "<wildcard host>")} call in source text.
     * <p>
     * <strong>This drives the controls, not the enforcement path.</strong> Enforcement is the
     * {@link #APPROVED_HOST} allow-list, which refuses everything that is not the approved constant
     * and so needs no catalogue of bad spellings. This pattern is retained because the controls need
     * a deny-shaped matcher to assert the separator handling against — a fixed literal string, since
     * the {@code -Ppre-commit} formatter normalises spacing and would silently erase such a shape
     * from a source specimen.
     * <p>
     * The wildcard hosts are the three spellings that bind every interface: IPv4 {@code 0.0.0.0},
     * IPv6 {@code ::}, and the empty host. A quoted literal is the only shape this can match by
     * construction — a host held in a constant carries no literal to match, which is exactly the
     * correct usage this must not flag.
     * <p>
     * <strong>Applied to whole-file content, never line by line.</strong> The {@code \\s*} runs match
     * newlines, so a wrapped call — {@code listen(}, then {@code 0,}, then {@code "0.0.0.0")} on
     * three physical lines — is caught. A per-line scan would miss it, and the ArchUnit rule misses
     * it too (it is still {@code listen(int, String)}), so a line-based sweep would leave the exact
     * bypass this pair exists to close. Reported by CodeRabbit on PR #255.
     * <p>
     * <strong>The port is matched as any single argument, not as a numeric literal.</strong> The
     * exposure is decided entirely by the HOST, so {@code listen(port, "0.0.0.0")} is the same
     * defect as {@code listen(0, "0.0.0.0")} and a {@code \\d+} port would have missed it — again in
     * a shape the bytecode rule also accepts. The port alternation spans one argument — plain text,
     * or a single level of nested parentheses so {@code listen(freePort(), "0.0.0.0")} is caught
     * too — without crossing the argument comma, which keeps a two-argument {@code listen} from
     * matching across an unrelated neighbouring call. Also reported by CodeRabbit on PR #255.
     * <p>
     * <strong>One level of nesting, stated as the limit it is.</strong> A regex cannot balance
     * arbitrary parentheses, so a doubly-nested port expression
     * ({@code listen(f(g()), "0.0.0.0")}) is out of this sweep's reach and always will be. That is
     * recorded rather than papered over: this pattern is a net, not a parser, and the honest way to
     * run it is knowing where its holes are.
     * <p>
     * <strong>Possessive quantifiers, and no {@code \\s*} beside the argument class.</strong>
     * {@code [^,()]} matches whitespace itself, so an adjacent {@code \\s*} makes the split between
     * them ambiguous and the engine backtracks over every division — super-linear on a long
     * non-matching line. The {@code \\s*} either side of the argument is therefore dropped (the class
     * absorbs that whitespace anyway) and both remaining quantifiers are possessive, which forbids
     * the backtracking outright rather than merely making it unlikely. Reported by Sonar
     * ({@code java:S8786}) on PR #255.
     */
    private static final Pattern WILDCARD_HOST_LISTEN = Pattern.compile(
            "\\." + SEPARATOR + "listen" + SEPARATOR
                    + "\\((?:[^,()\"]|\\([^()]*+\\))*+,\\s*+\"(?:0\\.0\\.0\\.0|::|)\"");

    private static final JavaClasses TEST_CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.ONLY_INCLUDE_TESTS)
            .importPackages(BASE_PACKAGE);

    /**
     * The specimen package is imported <em>separately</em> and by name, so the controls address
     * exactly their own fixtures rather than whatever the guarded selection happens to contain.
     */
    private static final JavaClasses SPECIMEN_CLASSES = new ClassFileImporter()
            .importPackages(SPECIMEN_PACKAGE);

    /**
     * Production is imported only so {@link MatchedControls#productionWildcardBinderIsOutOfScope()}
     * can assert the binder's host-bound call shape still holds before asserting the exclusion.
     */
    private static final JavaClasses PRODUCTION_CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(BASE_PACKAGE);

    private static final DescribedPredicate<JavaClass> IN_GUARDED_SELECTION =
            new DescribedPredicate<>("test classes outside the specimen package") {
                @Override
                public boolean test(JavaClass javaClass) {
                    return isGuarded(javaClass);
                }
            };

    /**
     * Whether a class is in the guarded selection. Only the specimen package is excluded wholesale;
     * {@code TlsEdgeProducerTest} and its nested classes are selected, and their four exempt sites are
     * handled per call by {@link #notBindABareEphemeralWildcard(Set)}.
     *
     * @param javaClass an imported test class
     * @return {@code true} when the rule checks the class
     */
    private static boolean isGuarded(JavaClass javaClass) {
        return !javaClass.getName().startsWith(SPECIMEN_PACKAGE + ".");
    }

    /**
     * Phrased positively — "must NOT call …" — and used with {@code classes().should(…)} rather than
     * {@code noClasses().should(…)}. That is deliberate: under the {@code no…} form ArchUnit inverts
     * event polarity, so a condition that emits {@code violated} events reports nothing at all and
     * the rule passes vacuously. Emitting {@code violated} from a positive rule keeps the polarity
     * unambiguous — the same reasoning {@link NoStoredOptionalArchTest} records.
     * <p>
     * Each violation event corresponds to the offending call itself rather than to its owner class,
     * so {@link MatchedControls#wildcardExemptionsAreExactlyTheBareBindSites()} can read back which
     * code units violated and how many offending calls each made.
     *
     * @param exemptSites the {@code owner#method(parameterTypes)} code units whose bare
     *                    {@code ServerSocket(int)} construction is skipped; a bare {@code listen(int)}
     *                    is reported regardless
     * @return the condition both the main rule and every control are checked against
     */
    private static ArchCondition<JavaClass> notBindABareEphemeralWildcard(Set<String> exemptSites) {
        return new ArchCondition<>("not call the single-int ServerSocket(int) constructor "
                + "nor the single-int listen(int) overload") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                for (JavaConstructorCall call : javaClass.getConstructorCallsFromSelf()) {
                    if (isBareServerSocketConstructor(call.getTarget())
                            && !exemptSites.contains(codeUnitOf(call))) {
                        events.add(violation(call, "new ServerSocket(int)",
                                "new ServerSocket(port, backlog, "
                                        + "InetAddress.getByName(LoopbackHost.ADDRESS))"));
                    }
                }
                for (JavaMethodCall call : javaClass.getMethodCallsFromSelf()) {
                    if (isBareListenOverload(call.getTarget())) {
                        events.add(violation(call, "listen(int)",
                                "listen(port, LoopbackHost.ADDRESS)"));
                    }
                }
            }
        };
    }

    /**
     * The code unit a call originates from, in the {@code owner#method(parameterTypes)} form
     * {@link #WILDCARD_SITE_EXEMPTIONS} uses.
     *
     * <p><strong>The parameter types are part of the key, not decoration.</strong>
     * {@code JavaCodeUnit#getName()} is name-granular, so every overload of a method collapses onto
     * one key. That is enough to defeat the carve-out documented as per-<em>site</em>: moving the
     * bare {@code ServerSocket(int)} out of an exempt method and into a same-named overload of it
     * leaves the main rule exempting the new overload, the exact-set control seeing the same four
     * strings, and the per-code-unit count still at four — a bare wildcard bind living in a code
     * unit whose justification was never written. Rendering the origin's own raw parameter types
     * makes each overload its own key, so the move is a new, unexempted site. Reported by
     * CodeRabbit on PR #308.
     *
     * <p>The types come from the origin code unit itself rather than from a hand-assembled shape,
     * so {@link #WILDCARD_SITE_EXEMPTIONS} has one rendering to match rather than a convention to
     * guess at. A primitive renders as {@code int}, a reference type by its fully-qualified name —
     * which is what ArchUnit's own {@code JavaClass#getName()} returns, and what
     * {@link MatchedControls#wildcardExemptionsAreExactlyTheBareBindSites()} proves the two sides
     * agree on.
     *
     * @param call a call found in an imported class
     * @return the originating code unit's owner class name, method name and parameter types
     */
    private static String codeUnitOf(JavaAccess<?> call) {
        JavaCodeUnit origin = call.getOrigin();
        String parameterTypes = origin.getRawParameterTypes().stream()
                .map(JavaClass::getName)
                .collect(Collectors.joining(", "));
        return origin.getOwner().getName() + "#" + origin.getName() + "(" + parameterTypes + ")";
    }

    private static ConditionEvent violation(JavaAccess<?> call, String spelling, String replacement) {
        return SimpleConditionEvent.violated(call,
                codeUnitOf(call) + " calls the bare " + spelling + " form at "
                        + call.getSourceCodeLocation() + " — that binds the dual-stack wildcard while "
                        + "the fixture dials loopback, which is the measured stall exposure. Use "
                        + replacement + " instead, or, where the wildcard bind is itself under test, "
                        + "add the code unit to WILDCARD_SITE_EXEMPTIONS with its justification "
                        + "recorded in place.");
    }

    private static boolean isBareServerSocketConstructor(ConstructorCallTarget target) {
        return target.getOwner().isEquivalentTo(ServerSocket.class) && isSingleIntParameter(target);
    }

    private static boolean isBareListenOverload(MethodCallTarget target) {
        return LISTEN.equals(target.getName()) && isSingleIntParameter(target);
    }

    /**
     * The {@code .java} sources the wildcard sweep scans.
     *
     * <p>A file is exempt from the sweep only when the bytecode rule exempts it <em>wholesale</em>,
     * and that agreement is the point: the sweep and the rule are two halves of one guard, so they
     * must not disagree about which files the guard protects. The specimen package is the one wholesale
     * exemption — it carries the sweep's own deliberate violations. {@code TlsEdgeProducerTest} is
     * scanned: its rule exemption is per site, and every exempt site is a
     * {@code ServerSocket(int)} construction, which the sweep never targets, so scanning the file
     * cannot reject anything the rule permits. The guard's own source is the other file left out, for
     * the reason given in {@link #isCarvedOutSource(Path)}.
     *
     * @return the guarded source files
     * @throws IOException when the source tree cannot be walked
     */
    private static List<Path> guardedSources() throws IOException {
        if (!Files.isDirectory(TEST_SOURCE_ROOT)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(TEST_SOURCE_ROOT)) {
            return walk.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !isCarvedOutSource(path))
                    .toList();
        }
    }

    /**
     * Whether a source path is outside the sweep's scope: the specimen package, which
     * {@link #isGuarded(JavaClass)} also excludes wholesale, and the guard's own source.
     *
     * @param path a source file
     * @return {@code true} when the sweep must not scan it
     */
    private static boolean isCarvedOutSource(Path path) {
        String normalised = path.toString().replace('\\', '/');
        return normalised.contains("/" + SPECIMEN_PACKAGE.replace('.', '/') + "/")
                // The guard's own source necessarily contains the literals it refuses — in the
                // patterns, the assertions and the prose explaining both. Scanning itself would make
                // it permanently red for the reason it exists.
                || normalised.endsWith("/LoopbackEphemeralBindArchTest.java");
    }

    /**
     * The host argument of every {@code listen(port, host)} call in {@code content}, as written.
     *
     * <p>Replaces the regex that used to match the whole call. A regex cannot balance parentheses,
     * so that pattern reached one nesting level and every deeper port expression was a bypass —
     * {@code listen(outer(inner()), "")} passed both halves of the guard. Widening the pattern again
     * would have added a sixth special case to a family whose general form is "hide the host behind
     * something the regex cannot see"; counting depth to the argument comma answers the whole family
     * instead.
     *
     * <p>Deliberately not a Java parser. It scans for the {@code listen} selector, walks the
     * argument list counting paren depth, and returns the text after the top-level comma. What it
     * does lex is every construct in which a {@code (} or {@code )} is not a delimiter — string
     * literals, text blocks, character literals, block comments and line comments (see
     * {@link #skipNonCode(String, int)}) — because each of those is otherwise a way to hide the
     * argument list's shape from the walk. That is enough to decide the one question asked of it,
     * and its limits are the caller's to state. Reported by CodeRabbit on PR #255.
     *
     * <p><strong>It fails closed on the host text.</strong> The returned argument is raw source,
     * compared verbatim against {@link #APPROVED_HOST}, so a comment written inside the argument
     * itself — {@code listen(0, LoopbackHost.ADDRESS /* ok *&#47;)} — is refused even though it is
     * correct code. That direction is deliberate: for a guard, rejecting a legitimate spelling
     * costs a reformat, while accepting an illegitimate one costs the property being guarded. Write
     * the constant plainly.
     *
     * @param content a source file's full text
     * @return one entry per two-argument {@code listen} call: the offset of the call and the host
     *         argument's source text, trimmed
     */
    private static List<int[]> listenHostArguments(String content, List<String> hostsOut) {
        List<int[]> found = new ArrayList<>();
        Matcher selector = LISTEN_SELECTOR.matcher(content);
        while (selector.find()) {
            int i = selector.end();
            int depth = 1;
            int commaAt = -1;
            while (i < content.length() && depth > 0) {
                int afterNonCode = skipNonCode(content, i);
                if (afterNonCode != i) {
                    i = afterNonCode;
                    continue;
                }
                char c = content.charAt(i);
                if ('(' == c) {
                    depth++;
                } else if (')' == c) {
                    depth--;
                } else if (',' == c && 1 == depth && commaAt < 0) {
                    commaAt = i;
                }
                i++;
            }
            if (0 == depth && commaAt > 0) {
                found.add(new int[]{selector.start()});
                hostsOut.add(content.substring(commaAt + 1, i - 1).trim());
            }
        }
        return found;
    }

    /**
     * Skips one non-code run — string, text block, character literal, block comment, line
     * comment — beginning at {@code start}.
     *
     * <p>This exists because the delimiter walk above must not read a {@code )} that is not a
     * delimiter. Tracking string literals alone was not enough: {@code listen(/* ) *&#47; 0, "")}
     * ends the argument scan on the comment's paren, so no host argument is recorded, the call is
     * skipped rather than judged, and it passes. The empty host is the one spelling the tree-wide
     * literal sweep deliberately does not carry — {@code ""} is far too common in unrelated code to
     * refuse tree-wide — so nothing else caught it either. Reported by CodeRabbit on PR #255.
     *
     * @param content a source file's full text
     * @param start   the offset to inspect
     * @return the offset just past the non-code run, or {@code start} when none begins here
     */
    private static int skipNonCode(String content, int start) {
        if (content.startsWith("\"\"\"", start)) {
            return endOf(content, content.indexOf("\"\"\"", start + 3), 3);
        }
        char c = content.charAt(start);
        if ('"' == c || '\'' == c) {
            return skipQuoted(content, start, c);
        }
        if (content.startsWith("/*", start)) {
            return endOf(content, content.indexOf("*/", start + 2), 2);
        }
        if (content.startsWith("//", start)) {
            return endOf(content, content.indexOf('\n', start + 2), 1);
        }
        return start;
    }

    /**
     * Resolves a closing-delimiter search to an offset, treating "not found" as end-of-input.
     *
     * <p>Running to the end is the deliberate reading of an unterminated run. The alternative —
     * resuming the delimiter walk inside what is actually a comment or a literal — is what this
     * whole helper exists to prevent, and it would make a truncated file the bypass.
     *
     * @param content     a source file's full text
     * @param closerAt    the offset the closing delimiter was found at, or {@code -1}
     * @param closerWidth the closing delimiter's length in characters
     * @return the offset just past the closing delimiter, or the content length when unterminated
     */
    private static int endOf(String content, int closerAt, int closerWidth) {
        return closerAt < 0 ? content.length() : closerAt + closerWidth;
    }

    /**
     * Skips a quoted run — a string literal or a character literal — honouring backslash escapes.
     *
     * @param content a source file's full text
     * @param start   the offset of the opening quote
     * @param quote   the quote character that closes the run
     * @return the offset just past the closing quote, or the content length when unterminated
     */
    private static int skipQuoted(String content, int start, char quote) {
        int i = start + 1;
        while (i < content.length()) {
            char c = content.charAt(i);
            if ('\\' == c) {
                i += 2;
            } else if (quote == c) {
                return i + 1;
            } else {
                i++;
            }
        }
        return content.length();
    }

    /**
     * The offset of the first Java Unicode escape in a source file, or {@code -1} if it holds none.
     *
     * <p>The scanner above reads raw source, but javac does not: JLS 3.3 translates {@code \}{@code
     * uXXXX} into the corresponding UTF-16 code unit as the very first step, <em>before</em> lexical
     * analysis. So {@code server.\}{@code u006cisten(0, "")} compiles as a call to {@code listen}
     * while matching no selector this class scans for, and the bytecode rule sees only the
     * host-bound {@code listen(int, String)} overload it accepts. With the empty host — the one
     * spelling the tree-wide literal sweep deliberately does not carry — that is a clean bypass of
     * every check here. Reported by CodeRabbit on PR #255.
     *
     * <p>Guarded source is <strong>refused</strong> rather than decoded. Decoding would mean
     * reimplementing a JLS translation step to keep a construct that has no legitimate use in this
     * tree; refusing costs nothing and cannot itself be subverted. Escaping an ASCII identifier is
     * not something anyone does by accident.
     *
     * <p>Only a <em>genuine</em> escape counts. Per JLS 3.3 a backslash begins one only when
     * preceded by an even number of backslashes, so the {@code "\\}{@code u0001"} that appears in
     * this tree's JSON and CRLF fixtures is two characters of string content and is left alone —
     * the reason this refusal starts with no exception to grandfather.
     *
     * @param content a source file's full text
     * @return the offset of the opening backslash, or {@code -1} when the file holds no escape
     */
    private static int unicodeEscapeIn(String content) {
        int i = 0;
        while (i < content.length()) {
            if ('\\' != content.charAt(i)) {
                i++;
                continue;
            }
            int run = 0;
            while (i + run < content.length() && '\\' == content.charAt(i + run)) {
                run++;
            }
            if (1 == run % 2 && i + run < content.length() && 'u' == content.charAt(i + run)) {
                return i + run - 1;
            }
            i += run;
        }
        return -1;
    }

    /**
     * The host arguments of every two-argument {@code listen} call in a source fragment, for the
     * controls that exercise the scanner against literal text rather than a source specimen.
     *
     * @param fragment source text
     * @return the host arguments, in call order
     */
    private static List<String> hostsOf(String fragment) {
        List<String> hosts = new ArrayList<>();
        listenHostArguments(fragment, hosts);
        return hosts;
    }

    /**
     * The 1-based line a character offset falls on, so a whole-file match still reports a location
     * a reader can open.
     *
     * @param content the file content the offset indexes into
     * @param offset  the match's start offset
     * @return the 1-based line number
     */
    private static int lineOf(String content, int offset) {
        int line = 1;
        for (int i = 0; i < offset; i++) {
            if ('\n' == content.charAt(i)) {
                line++;
            }
        }
        return line;
    }

    private static boolean isSingleIntParameter(CodeUnitCallTarget target) {
        var parameters = target.getRawParameterTypes();
        return parameters.size() == 1 && parameters.get(0).isEquivalentTo(int.class);
    }

    private static boolean isHostBoundListenOverload(MethodCallTarget target) {
        if (!LISTEN.equals(target.getName())) {
            return false;
        }
        var parameters = target.getRawParameterTypes();
        return parameters.size() == 2
                && parameters.get(0).isEquivalentTo(int.class)
                && parameters.get(1).isEquivalentTo(String.class);
    }

    private static boolean callsHostBoundListen(JavaClass javaClass) {
        return javaClass.getMethodCallsFromSelf().stream()
                .anyMatch(call -> isHostBoundListenOverload(call.getTarget()));
    }

    private static boolean callsBareListen(JavaClass javaClass) {
        return javaClass.getMethodCallsFromSelf().stream()
                .anyMatch(call -> isBareListenOverload(call.getTarget()));
    }

    private static ArchRule ruleAgainst(String fullyQualifiedName) {
        return classes()
                .that().haveFullyQualifiedName(fullyQualifiedName)
                .should(notBindABareEphemeralWildcard(WILDCARD_SITE_EXEMPTIONS))
                .allowEmptyShould(true);
    }

    @Test
    @DisplayName("Test fixtures must not bind a bare ephemeral wildcard socket")
    void fixturesMustNotBindABareEphemeralWildcard() {
        ArchRule rule = classes()
                .that(IN_GUARDED_SELECTION)
                .should(notBindABareEphemeralWildcard(WILDCARD_SITE_EXEMPTIONS))
                .because("a wildcard ephemeral bind that is later dialled on loopback can coexist with a "
                        + "foreign 127.0.0.1 listener on the same port, and the kernel then routes the "
                        + "fixture's own client to that other process, which never answers; binding "
                        + "through LoopbackHost.ADDRESS makes the bind collide instead of coexist");

        rule.check(TEST_CLASSES);
    }

    /**
     * Guards the guard. Three ways this rule could pass while protecting nothing, each closed by one
     * assertion below: the test-tree import resolves to no classes at all; the specimen package
     * stops resolving, silently disarming every control; or the call-scanning machinery sees no
     * {@code listen} calls in the selection, in which case zero violations says nothing about
     * whether a bare bind would have been found.
     * <p>
     * The third is the one the controls cannot cover. They exercise their own hardcoded specimen
     * package, so they prove the mechanism works while saying nothing about whether the real
     * selection is still being scanned. Requiring a host-bound {@code listen(int, String)} call in
     * the selection is the positive evidence that it is — after the loopback conversion, every live
     * fixture in this tree makes one.
     * <p>
     * Deliberately direct counts rather than {@link ArchRule}s with always-true conditions: any such
     * condition risks failing for its own reason instead of for emptiness, which would make this
     * guard red for a reason unrelated to the gap it exists to detect.
     */
    @Test
    @DisplayName("Loopback-bind guard is non-vacuous: selection, specimens and a host-bound listen call all resolve")
    void guardIsNonVacuous() {
        long guarded = TEST_CLASSES.stream().filter(IN_GUARDED_SELECTION).count();
        long specimens = SPECIMEN_CLASSES.stream().count();
        boolean sawHostBoundListen = TEST_CLASSES.stream()
                .filter(IN_GUARDED_SELECTION)
                .anyMatch(LoopbackEphemeralBindArchTest::callsHostBoundListen);

        assertAll("the loopback-bind guard is non-vacuous",
                () -> assertTrue(guarded > 0,
                        "The guarded selection resolved to NO test classes — the rule above is checking "
                                + "nothing. Either ONLY_INCLUDE_TESTS stopped matching this build's output "
                                + "layout, or BASE_PACKAGE was renamed."),
                () -> assertTrue(specimens > 0,
                        "The specimen package '" + SPECIMEN_PACKAGE + "' resolved to NO classes, so every "
                                + "control below is exercising an empty set and proves nothing."),
                () -> assertTrue(sawHostBoundListen,
                        "No class in the guarded selection was seen calling the host-bound "
                                + "listen(int, String) form. Zero violations is then uninformative: it "
                                + "cannot be told apart from a scan that sees no bind calls at all."));
    }

    @Nested
    @DisplayName("Wildcard host literal sweep")
    class WildcardHostLiteralSweep {

        /**
         * Closes the gap the bytecode rule structurally cannot reach. {@code listen(0, "0.0.0.0")}
         * and {@code listen(0, LoopbackHost.ADDRESS)} are the same call target — same name, same
         * parameter types — so {@link #isHostBoundListenOverload} accepts both and the rule above
         * treats the first as safe. Vert.x reads {@code "0.0.0.0"} as the wildcard host, so that
         * spelling reconstitutes the exact bind the guard exists to refuse, in a form the guard
         * cannot see.
         * <p>
         * The discriminator is the argument's <em>text</em>, which lives in the source rather than
         * the bytecode — hence a source sweep rather than a wider ArchUnit rule. Reported by
         * CodeRabbit on PR #255.
         */
        @Test
        @DisplayName("No fixture passes a wildcard host literal to the host-bound listen overload")
        void noFixturePassesAWildcardHostLiteral() throws Exception {
            List<String> offenders = new ArrayList<>();
            for (Path source : guardedSources()) {
                String content = Files.readString(source);
                List<String> hosts = new ArrayList<>();
                List<int[]> calls = listenHostArguments(content, hosts);
                int escapeAt = unicodeEscapeIn(content);
                if (escapeAt >= 0) {
                    offenders.add(source.getFileName() + ":" + lineOf(content, escapeAt)
                            + " — Unicode escape in guarded source");
                }
                for (int i = 0; i < calls.size(); i++) {
                    if (!APPROVED_HOST.equals(hosts.get(i))) {
                        offenders.add(source.getFileName() + ":" + lineOf(content, calls.get(i)[0])
                                + " — host argument " + hosts.get(i));
                    }
                }
            }

            assertTrue(offenders.isEmpty(),
                    "A fixture binds an ephemeral port to a wildcard host literal. That is the "
                            + "measured stall exposure in the two-argument spelling, and the bytecode "
                            + "rule above cannot see it — listen(int, String) is one call target "
                            + "whatever the host string. Bind through LoopbackHost.ADDRESS instead. "
                            + "Offenders: " + offenders);
        }

        /**
         * The matched positive control. Without it, a sweep whose regex stopped matching — or one
         * pointed at a directory that no longer holds sources — would report zero offenders and be
         * indistinguishable from a clean tree.
         */
        @Test
        @DisplayName("The sweep finds the specimen's deliberate wildcard host literal (positive control)")
        void sweepFindsTheDeliberateWildcardHostLiteral() throws Exception {
            Path specimen = TEST_SOURCE_ROOT.resolve(
                    "de/cuioss/sheriff/gateway/arch/specimen/WildcardEphemeralBindSpecimen.java");

            assertTrue(Files.exists(specimen),
                    "The wildcard specimen source is missing at " + specimen + ", so the sweep's "
                            + "positive control is exercising nothing.");

            String content = Files.readString(specimen);
            long matches = WILDCARD_HOST_LISTEN.matcher(content).results().count();

            assertEquals(4, matches,
                    "The sweep must match ALL FOUR deliberate violations in the specimen: the "
                            + "single-line listen(0, \"0.0.0.0\"), the one wrapped across lines, the "
                            + "one whose port is a variable, and the one whose port is a nested "
                            + "call. Each was a "
                            + "real bypass at some point in this guard's history, and each is a shape "
                            + "the bytecode rule also accepts — so a count below four means the "
                            + "sweep has regressed to a narrower predicate and its clean verdict over "
                            + "the rest of the tree covers less than it appears to. Found "
                            + matches + ".");

            assertTrue(WRAPPED_WILDCARD_CALL.matcher(content).find(),
                    "The wrapped specimen no longer spans multiple physical lines. The count "
                            + "assertion above cannot detect that — joining the call leaves four "
                            + "violations and still passes — so this shape needs its own check. "
                            + "Without it a formatter could silently retire the multi-line coverage "
                            + "while every count stayed green.");
        }

        /**
         * The scanner's host-argument extraction, pinned against literal fixtures so it does not depend
         * on any specimen file: every call shape, comment and literal form the walk has to read
         * correctly or refuse.
         */
        @Test
        @DisplayName("The scanner extracts the host argument whatever shape the call is written in")
        void scannerExtractsTheHostArgumentWhateverTheShape() {
            assertAll("the scanner extracts the host argument whatever shape it is written in",
                    () -> assertEquals(List.of("\"0.0.0.0\""), hostsOf("s.listen(0, \"0.0.0.0\");")),
                    () -> assertEquals(List.of("\"::\""), hostsOf("s.listen(0, \"::\");")),
                    () -> assertEquals(List.of("\"\""), hostsOf("s.listen(0, \"\");")),
                    () -> assertEquals(List.of("\"127.0.0.1\""), hostsOf("s.listen(0, \"127.0.0.1\");")),
                    () -> assertEquals(List.of("\"0.0.\" + \"0.0\""), hostsOf("s.listen(0, \"0.0.\" + \"0.0\");")),
                    () -> assertEquals(List.of("\"\""), hostsOf("s.listen(outer(inner()), \"\");"),
                            "A doubly-nested port expression with an empty host must still yield its "
                                    + "host argument. This exact shape passed the previous "
                                    + "regex-based sweep, which reached one nesting level."));

            assertAll("a paren hidden in non-code must not be read as the argument list's end",
                    () -> assertEquals(List.of("\"\""), hostsOf("s.listen(/* ) */ 0, \"\");"),
                            "CodeRabbit's reported bypass. A block comment holding a close-paren "
                                    + "ended the walk before any top-level comma, so NO host "
                                    + "argument was recorded and the call was skipped rather than "
                                    + "judged — it passed. The empty host is the one spelling the "
                                    + "tree-wide literal sweep deliberately does not carry, because "
                                    + "\"\" is far too common in unrelated code to refuse tree-wide, "
                                    + "so nothing else caught it either."),
                    () -> assertEquals(List.of("\"\""), hostsOf("s.listen(0 /* ) */, \"\");"),
                            "The same comment placed after the port instead of before it. Also a "
                                    + "real bypass: the walk ended on the comment's paren, again "
                                    + "before the comma."),
                    () -> assertEquals(List.of("\"\""), hostsOf("s.listen(f(')'), \"\");"),
                            "A close-paren inside a character literal is not a delimiter either, and "
                                    + "the previous lexer tracked only string literals. Third real "
                                    + "bypass of the three."));

            assertAll("constructs the old lexer mis-read but happened to refuse anyway",
                    () -> assertEquals(1, hostsOf("s.listen(0, // )\n\"\");").size(),
                            "A line comment before the host. This was never a bypass — the old "
                                    + "lexer stopped on the comment's paren and read the host as "
                                    + "\"//\", which is not the approved constant, so it was refused "
                                    + "for the wrong reason. It is a control because being refused "
                                    + "by accident is not the same as being read correctly, and the "
                                    + "accident is not a property anything held in place."),
                    () -> assertNotEquals(APPROVED_HOST, hostsOf("s.listen(0, // )\n\"\");").getFirst(),
                            "The extracted text carries the comment, so it is not the bare approved "
                                    + "constant and the call is refused. That is the fail-closed "
                                    + "direction described on the scanner."),
                    () -> assertEquals(List.of("\"\""), hostsOf("s.listen(f('\\''), \"\");"),
                            "An escaped quote inside a character literal must not end the literal "
                                    + "early and hand the walk back a stray delimiter."),
                    () -> assertEquals(List.of("\"\""), hostsOf("s.listen(g(\"\"\")\"\"\"), \"\");"),
                            "A close-paren inside a text block. Java 25 text blocks open with three "
                                    + "quotes, which a single-quote-at-a-time string lexer reads as "
                                    + "an empty string followed by an opening quote."));
        }

        /**
         * The Unicode-escape guard: a Unicode escape is translated before lexing (JLS 3.3), so an escaped
         * selector must be refused while an escaped backslash must not be.
         */
        @Test
        @DisplayName("A Unicode-escaped selector is refused, and an escaped backslash is not")
        void unicodeEscapedSelectorIsRefusedAndEscapedBackslashIsNot() {
            assertAll("a Unicode-escaped selector is refused, and an escaped backslash is not",
                    () -> assertTrue(unicodeEscapeIn("server.\\u006cisten(0, \"\");") >= 0,
                            "javac translates \\uXXXX before lexing (JLS 3.3), so this compiles as a "
                                    + "call to listen while matching no selector the sweep scans "
                                    + "for. The bytecode rule sees only the host-bound overload it "
                                    + "accepts, and the empty host is the one spelling the tree-wide "
                                    + "literal sweep does not carry — a clean bypass of every check "
                                    + "here. Reported by CodeRabbit on PR #255."),
                    () -> assertEquals(-1, unicodeEscapeIn("assertTrue(m.contains(\"\\\\u000D\"));"),
                            "An ESCAPED backslash before the u is two characters of string content, "
                                    + "not an escape — JLS 3.3 makes a backslash eligible only when "
                                    + "preceded by an even number of backslashes. This tree's JSON "
                                    + "and CRLF fixtures carry exactly this shape, and flagging them "
                                    + "would make the refusal start with exceptions to grandfather."),
                    () -> assertEquals(-1, unicodeEscapeIn("s.listen(0, LoopbackHost.ADDRESS);"),
                            "Ordinary source holds no escape."),
                    () -> assertTrue(unicodeEscapeIn("x = \"\\\\\\u0041\";") >= 0,
                            "THREE backslashes: the first two are an escaped backslash, the third is "
                                    + "eligible and does begin an escape."));
        }

        /** The allow-list direction: only the single-owner constant passes. */
        @Test
        @DisplayName("The allow-list rejects every host that is not the approved constant")
        void allowListRejectsEveryHostThatIsNotTheApprovedConstant() {
            assertAll("the allow-list rejects every host that is not the approved constant",
                    () -> assertNotEquals(APPROVED_HOST, hostsOf("s.listen(0, \"0.0.0.0\");").getFirst()),
                    () -> assertNotEquals(APPROVED_HOST, hostsOf("s.listen(0, \"::\");").getFirst()),
                    () -> assertNotEquals(APPROVED_HOST, hostsOf("s.listen(0, \"\");").getFirst()),
                    () -> assertNotEquals(APPROVED_HOST,
                            hostsOf("s.listen(0, \"0.0.\" + \"0.0\");").getFirst(),
                            "A host assembled by concatenation evaluates to the wildcard 0.0.0.0 while "
                                    + "matching no wildcard literal, so the deny-list this check "
                                    + "replaced passed it. Reported by CodeRabbit on PR #255; the "
                                    + "allow-list rejects it because it is not the approved constant, "
                                    + "without having to recognise what it evaluates to."),
                    () -> assertNotEquals(APPROVED_HOST, hostsOf("s.listen(0, \"127.0.0.1\");").getFirst(),
                            "Even a correct loopback address written as a bare literal is rejected: the "
                                    + "single-owner constant is the point, so that changing the "
                                    + "address stays a one-line change."),
                    () -> assertEquals(APPROVED_HOST, hostsOf("s.listen(0, LoopbackHost.ADDRESS);").getFirst(),
                            "The one approved spelling must pass, or the allow-list fails every "
                                    + "fixture in the tree and the guard is useless rather than strict."));
        }

        /** Separator spellings a formatter would not preserve in a source specimen, pinned in strings. */
        @Test
        @DisplayName("The sweep matches separator forms a formatter would not preserve in a specimen")
        void sweepMatchesSeparatorFormsAFormatterWouldNotPreserve() {
            assertAll("separator forms a formatter would not preserve in a source specimen",
                    () -> assertTrue(WILDCARD_HOST_LISTEN
                                    .matcher("server./* c */listen(0, \"0.0.0.0\")").find(),
                            "The sweep does not match a block comment between the selector dot and "
                                    + "listen. That is legal Java and the bytecode rule accepts it "
                                    + "too, so the bypass would sit open in both halves of the guard."),
                    () -> assertTrue(WILDCARD_HOST_LISTEN
                                    .matcher("server.// c\nlisten(0, \"0.0.0.0\")").find(),
                            "The sweep does not match a line comment before listen — the same bypass "
                                    + "in its other spelling."),
                    () -> assertFalse(WILDCARD_HOST_LISTEN
                                    .matcher("server./* c */listen(0, LoopbackHost.ADDRESS)").find(),
                            "The sweep flags a comment-interleaved LOOPBACK bind. Tolerating comments "
                                    + "must not cost the discrimination the sweep exists for."));

            assertTrue(WILDCARD_HOST_LISTEN.matcher("server . listen(0, \"0.0.0.0\")").find(),
                    "The sweep does not match a spaced selector. Java permits `server . listen(...)`, "
                            + "a line break included, so that spelling would pass both this sweep and "
                            + "the bytecode rule. Asserted against a literal here rather than a source "
                            + "specimen ON PURPOSE: the -Ppre-commit formatter closes the spacing up, "
                            + "so a specimen carrying this shape is normalised on the next gate run "
                            + "and its coverage disappears while the violation count stays green — "
                            + "the same silent retirement the multi-line check below exists to catch. "
                            + "A shape the formatter will not preserve has to be pinned in a string.");
        }

        /**
         * The matched negative control: the sweep must NOT flag the loopback-bound spelling. Without
         * it, a pattern that matched every {@code listen(int, String)} call would pass the positive
         * control above while flagging every correct site.
         */
        @Test
        @DisplayName("The sweep leaves the loopback-bound spelling alone (negative control)")
        void sweepDoesNotFlagTheLoopbackBoundSpelling() throws Exception {
            Path specimen = TEST_SOURCE_ROOT.resolve(
                    "de/cuioss/sheriff/gateway/arch/specimen/LoopbackEphemeralBindSpecimen.java");

            assertTrue(Files.exists(specimen), "The loopback specimen source is missing at " + specimen);
            assertFalse(WILDCARD_HOST_LISTEN.matcher(Files.readString(specimen)).find(),
                    "The sweep flags the host-bound loopback spelling, so it does not discriminate "
                            + "between a wildcard literal and a correct bind.");
        }

        /**
         * Closes the constant-indirection path: a fixture can defeat the call-site sweep by holding
         * the wildcard host in a field and passing that, which leaves no literal at the call and no
         * distinguishable signature for the bytecode rule. Refusing the literal anywhere in a
         * guarded source needs no data-flow analysis and costs nothing, because a fixture that must
         * bind loopback has no legitimate use for one.
         */
        @Test
        @DisplayName("No guarded fixture holds a wildcard host literal at all")
        void noGuardedFixtureHoldsAWildcardHostLiteral() throws Exception {
            List<String> offenders = new ArrayList<>();
            for (Path source : guardedSources()) {
                String content = Files.readString(source);
                Matcher matcher = WILDCARD_HOST_LITERAL.matcher(content);
                while (matcher.find()) {
                    offenders.add(source.getFileName() + ":" + lineOf(content, matcher.start()));
                }
            }

            assertTrue(offenders.isEmpty(),
                    "A guarded fixture holds a wildcard host literal. Even where it is not passed "
                            + "to listen() directly, holding it is how the call-site sweep gets "
                            + "bypassed — assign it to a constant, pass the constant, and neither "
                            + "half of this guard can see it. Bind through LoopbackHost.ADDRESS. "
                            + "Offenders: " + offenders);
        }

        /**
         * The tree-wide sweep's matched controls. The positive reads the specimen directly, since
         * the specimen package is excluded from the guarded set it scans.
         */
        @Test
        @DisplayName("The literal sweep finds the specimen's wildcard hosts and spares the loopback one")
        void literalSweepDiscriminates() {
            Path wildcard = TEST_SOURCE_ROOT.resolve(
                    "de/cuioss/sheriff/gateway/arch/specimen/WildcardEphemeralBindSpecimen.java");
            Path loopback = TEST_SOURCE_ROOT.resolve(
                    "de/cuioss/sheriff/gateway/arch/specimen/LoopbackEphemeralBindSpecimen.java");

            assertAll("the tree-wide literal sweep discriminates",
                    () -> assertTrue(WILDCARD_HOST_LITERAL.matcher(Files.readString(wildcard)).find(),
                            "The sweep no longer finds the wildcard specimen's host literals, so its "
                                    + "clean verdict over the rest of the tree proves nothing."),
                    () -> assertFalse(WILDCARD_HOST_LITERAL.matcher(Files.readString(loopback)).find(),
                            "The sweep flags the loopback specimen, so it does not discriminate "
                                    + "between a wildcard host and a correct one."),
                    () -> assertTrue(WILDCARD_HOST_LITERAL.matcher("\"::\"").find(),
                            "The IPv6 wildcard literal is not matched; only 0.0.0.0 would be."),
                    () -> assertFalse(WILDCARD_HOST_LITERAL.matcher("\"127.0.0.1\"").find(),
                            "A loopback literal is matched as a wildcard host."));
        }

        /**
         * The sweep exempts a file only where the bytecode rule exempts it wholesale. A file whose
         * rule exemption is per site — {@code TlsEdgeProducerTest} — is scanned, because every
         * exempt site is a {@code ServerSocket(int)} construction the sweep never targets. Without
         * the first assertion, a file-level exclusion could quietly return and leave a whole fixture
         * outside the sweep while the rule guards it, so the two halves of one guard would again
         * disagree about what they protect.
         */
        @Test
        @DisplayName("The sweep exempts only the files the bytecode rule exempts wholesale")
        void sweepScopeMatchesRuleScope() throws Exception {
            List<Path> scanned = guardedSources();

            assertAll("the sweep's scope mirrors isGuarded()",
                    () -> assertTrue(scanned.stream().anyMatch(p -> p.toString()
                                    .replace('\\', '/').endsWith("/TlsEdgeProducerTest.java")),
                            "The sweep does not scan TlsEdgeProducerTest. The bytecode rule guards "
                                    + "that class except four ServerSocket(int) sites, none of which "
                                    + "the sweep targets, so excluding the file leaves its listen "
                                    + "calls and host literals unchecked for no reason the rule "
                                    + "shares."),
                    () -> assertTrue(scanned.stream().noneMatch(p -> p.toString()
                                    .replace('\\', '/').contains("/arch/specimen/")),
                            "The sweep scans the specimen package, whose whole purpose is to hold "
                                    + "deliberate violations — every run would report them as "
                                    + "offenders."),
                    () -> assertTrue(scanned.stream().anyMatch(p -> p.toString()
                                    .replace('\\', '/').endsWith("/AwaitsTest.java")),
                            "The sweep skips the specimen package AND misses an ordinary fixture, so "
                                    + "the exclusions have over-reached and the sweep is covering less "
                                    + "than it claims."));
        }

        /** Non-vacuity: the sweep must actually be reading a populated source tree. */
        @Test
        @DisplayName("Wildcard sweep is non-vacuous: the guarded source set resolves")
        void sweepIsNonVacuous() throws Exception {
            assertTrue(Files.isDirectory(TEST_SOURCE_ROOT),
                    "The test source root did not resolve to a directory at " + TEST_SOURCE_ROOT
                            + ", so the sweep scanned nothing and its clean verdict is empty.");
            assertTrue(guardedSources().size() > 1,
                    "The guarded source set resolved to at most one file, which cannot be the whole "
                            + "test tree — the sweep is scanning far less than it claims.");
        }
    }

    @Nested
    @DisplayName("Matched controls")
    class MatchedControls {

        /**
         * Negative control: proves the rule actually fails on a real bare wildcard bind, in both
         * banned spellings.
         * <p>
         * <strong>{@code allowEmptyShould(true)} is deliberate and must not be removed.</strong> If
         * the specimen ever stops resolving, that setting makes {@code check} pass, which makes
         * {@code assertThrows} fail loudly and tells us the control has stopped controlling
         * anything. Removing it would invert that: an unresolved specimen would make {@code check}
         * throw on emptiness, {@code assertThrows} would be satisfied by the wrong exception, and
         * the test would go green while proving nothing.
         */
        @Test
        @DisplayName("Guard detects a deliberately wildcard-bound specimen (negative control)")
        void guardFailsOnWildcardSpecimen() {
            ArchRule rule = ruleAgainst(WILDCARD_SPECIMEN);

            assertThrows(AssertionError.class,
                    () -> rule.check(SPECIMEN_CLASSES),
                    "The guard must fail on WildcardEphemeralBindSpecimen's new ServerSocket(0) and "
                            + "listen(0) — if it does not, either the specimen's call sites were widened "
                            + "to a host-bound overload or the specimen no longer resolves");
        }

        /**
         * Matched positive control: the same rule against the host-bound near-miss must pass.
         * Without this, a rule that failed on every bind would satisfy the negative control alone;
         * this is what proves the guard discriminates between the bare and the host-bound overload.
         */
        @Test
        @DisplayName("Guard accepts the matched host-bound specimen (positive control)")
        void guardPassesOnLoopbackSpecimen() {
            ArchRule rule = ruleAgainst(LOOPBACK_SPECIMEN);

            assertDoesNotThrow(() -> rule.check(SPECIMEN_CLASSES),
                    "The guard must accept LoopbackEphemeralBindSpecimen, which binds "
                            + LoopbackHost.ADDRESS + " through the host-bound overloads — a rule that "
                            + "failed here would be always-failing rather than discriminating");
        }

        /**
         * The non-vacuity leg for the per-site exemption (the fitness-function shape of
         * {@code doc/development/test-corpus-integrity.adoc}). The same condition, run <em>without</em> any exemption against {@code TlsEdgeProducerTest} and
         * its nested classes, must report exactly the code units {@link #WILDCARD_SITE_EXEMPTIONS}
         * names — no more, no fewer.
         * <p>
         * Each direction closes a distinct way for the exemption to rot. An entry that no longer
         * matches a bare bind (a renamed test, a holder moved to another method, a mistyped nested
         * class) would otherwise exempt nothing while still reading as a justified carve-out. A new
         * bare bind in any other code unit of the class shows up as an extra violating code unit —
         * which the main rule also reports, but this control additionally names it as a failure of
         * the exemption list rather than of an ordinary fixture.
         * <p>
         * <strong>One bare bind per exempt code unit, pinned by count.</strong> The set comparison
         * alone works at code-unit granularity, so a second {@code ServerSocket(int)} added inside
         * one of the four exempt code units would collapse into the existing set entry — and the
         * main rule exempts it too, so the four-site exemption would widen silently while every
         * check stayed green. The condition emits one violation event per offending call rather than
         * per class, so this control also asserts that the number of violating events equals
         * {@link #WILDCARD_SITE_EXEMPTIONS}{@code .size()}. Together the two assertions hold each
         * exempt code unit to exactly one bare bind: the set proves which code units bind, the count
         * proves none of them binds twice.
         * <p>
         * <strong>"Code unit" here means a signature, not a name.</strong> Both assertions compare
         * {@link #codeUnitOf(JavaAccess)} renderings, which carry the origin's parameter types, so a
         * bare bind moved into a same-named overload of an exempt method is a key neither side has
         * seen: it is absent from the exemptions and present in the violations, and the set
         * comparison fails. Under a name-only key that move would have been invisible to both
         * assertions and to the main rule at once — the gap CodeRabbit reported on PR #308 — and the
         * claim above would have held only for the name, not for the site.
         */
        @Test
        @DisplayName("The wildcard exemptions are exactly the bare bind sites in TlsEdgeProducerTest, one bind each (exact-set control)")
        void wildcardExemptionsAreExactlyTheBareBindSites() {
            List<JavaClass> fixture = TEST_CLASSES.stream()
                    .filter(javaClass -> TLS_EDGE_PRODUCER_TEST.equals(javaClass.getName())
                            || javaClass.getName().startsWith(TLS_EDGE_PRODUCER_TEST + "$"))
                    .toList();
            assertTrue(fixture.stream().anyMatch(javaClass -> TLS_EDGE_PRODUCER_TEST.equals(javaClass.getName())),
                    TLS_EDGE_PRODUCER_TEST + " did not resolve in the test import, so this control "
                            + "compares the exemption list against nothing");

            ArchCondition<JavaClass> unexempted = notBindABareEphemeralWildcard(Set.of());
            ConditionEvents events = ConditionEvents.Factory.create();
            fixture.forEach(javaClass -> unexempted.check(javaClass, events));
            Collection<ConditionEvent> violating = events.getViolating();
            Set<String> violatingCodeUnits = new HashSet<>();
            violating.forEach(event -> event.handleWith((correspondingObjects, _) ->
                    correspondingObjects.forEach(corresponding ->
                            violatingCodeUnits.add(codeUnitOf((JavaAccess<?>) corresponding)))));

            assertAll("each exempt code unit in TlsEdgeProducerTest must contain exactly one bare bind",
                    () -> assertEquals(WILDCARD_SITE_EXEMPTIONS, violatingCodeUnits,
                            "Without the exemption, the bare wildcard binds in TlsEdgeProducerTest must be "
                                    + "exactly the exempted code units. An exempted entry missing from the "
                                    + "violations is stale and exempts nothing; a violation missing from the "
                                    + "exemptions is a new wildcard bind that nobody justified."),
                    () -> assertEquals(WILDCARD_SITE_EXEMPTIONS.size(), violating.size(),
                            "Without the exemption, TlsEdgeProducerTest must make exactly one bare "
                                    + "wildcard bind per exempted code unit. A count above the number of "
                                    + "exempted code units means a second bare bind was added inside an "
                                    + "exempt code unit, where the set comparison cannot see it and the "
                                    + "main rule exempts it — the exemption has widened without anyone "
                                    + "justifying the extra socket."));
        }

        /**
         * Matched positive control for the scope boundary: production's deliberate wildcard binder
         * must stay outside both halves of the guard.
         * <p>
         * The order of the assertions is load-bearing. "Not selected" is trivially true of a class
         * that makes no bind call at all, so the call shape is asserted first: {@code SniFrontListener}
         * binds through the host-bound {@code listen(int, String)} overload and no longer through the
         * bare {@code listen(int)} one. Its host argument is a field that the delegating constructor
         * defaults to the Vert.x wildcard, not {@code LoopbackHost.ADDRESS}, so the source sweep's
         * allow-list is now the half that would reject production if the scope ever widened — which is
         * why the sweep's source set is asserted to exclude it too. Only then does the exclusion mean
         * anything.
         *
         * @throws Exception when the guarded source tree cannot be walked
         */
        @Test
        @DisplayName("Production's deliberate wildcard binder stays out of scope (positive control)")
        void productionWildcardBinderIsOutOfScope() throws Exception {
            Optional<JavaClass> binder = PRODUCTION_CLASSES.stream()
                    .filter(javaClass -> PRODUCTION_WILDCARD_BINDER.equals(javaClass.getName()))
                    .findFirst();
            assertTrue(binder.isPresent(),
                    PRODUCTION_WILDCARD_BINDER + " did not resolve in the production import, so this "
                            + "control cannot establish anything about the scope boundary");

            assertAll("production binds through the host-bound overload only",
                    () -> assertTrue(callsHostBoundListen(binder.get()),
                            PRODUCTION_WILDCARD_BINDER + " no longer calls the host-bound listen(int, String) "
                                    + "overload, so it is no longer the near-miss this control needs. Either "
                                    + "production changed its bind, in which case retarget this control, or "
                                    + "the overload matcher stopped matching, in which case the whole guard is "
                                    + "blind"),
                    () -> assertFalse(callsBareListen(binder.get()),
                            PRODUCTION_WILDCARD_BINDER + " calls the bare listen(int) overload again. The "
                                    + "front listener is meant to bind the host its constructor was given; "
                                    + "the bare overload ignores it and always binds the wildcard"));

            assertFalse(TEST_CLASSES.stream()
                            .anyMatch(javaClass -> PRODUCTION_WILDCARD_BINDER.equals(javaClass.getName())),
                    PRODUCTION_WILDCARD_BINDER + " appeared in the guarded test selection. The guard "
                            + "would demand a loopback bind from production, which binds its configured "
                            + "public port on purpose — fix the import scope rather than the production "
                            + "bind");

            assertTrue(guardedSources().stream().noneMatch(p -> p.toString()
                            .replace('\\', '/').endsWith("/SniFrontListener.java")),
                    "The wildcard sweep scans SniFrontListener.java. Its host-bound listen call passes a "
                            + "host field rather than LoopbackHost.ADDRESS, so the sweep's allow-list would "
                            + "report production — fix the sweep's source root rather than the production "
                            + "bind");
        }
    }
}

package cp2025;

import java.util.List;
import java.util.Map;

import cp2025.engine.*;


/**
 * Comprehensive test suite for ParallelDeriver
 * Demonstrates correctness and concurrency handling
 */
public class ParallelDeriverTests {

    /**
     * Test 1: Single Query - Should work exactly like SimpleDeriver
     */

    public static void testSingleQuery() throws Exception {
        String program = """
                Constants: a, b
                Rules:
                    blue(b) :- .
                    red(X) :- blue(X), blue(b).
                Queries: blue(a), blue(b), red(b)
                """;

        Datalog.Program input = Parser.parseProgram(program);
        AbstractOracle oracle = new NullOracle();

        // Compare results
        AbstractDeriver simpleDeriver = new SimpleDeriver();
        AbstractDeriver parallelDeriver = new ParallelDeriver(5);

        Map<Datalog.Atom, Boolean> simpleResults = simpleDeriver.derive(input, oracle);
        Map<Datalog.Atom, Boolean> parallelResults = parallelDeriver.derive(input, oracle);

        assert simpleResults.equals(parallelResults) : "Results differ!";
        System.out.println("✓ Test 1 PASSED: Single query");
    }

    /**
     * Test 2: Multiple Independent Queries - Parallelization benefit
     */
    public static void testIndependentQueries() throws Exception {
        String program = """
                Constants: a, b, c, d
                Rules:
                    path(a, b) :- .
                    path(b, c) :- .
                    path(c, d) :- .
                    reachable(X, Y) :- path(X, Y).
                    reachable(X, Z) :- path(X, Y), reachable(Y, Z).
                Queries: reachable(a, b), reachable(b, c), reachable(c, d)
                """;

        Datalog.Program input = Parser.parseProgram(program);
        AbstractOracle oracle = new NullOracle();

        long startParallel = System.nanoTime();
        AbstractDeriver parallelDeriver = new ParallelDeriver(3);
        Map<Datalog.Atom, Boolean> results = parallelDeriver.derive(input, oracle);
        long endParallel = System.nanoTime();

        // All three should be true
        for (Boolean v : results.values()) {
            assert v : "Expected derivable!";
        }
        System.out.println("✓ Test 2 PASSED: Independent queries");
        System.out.println("  Time: " + (endParallel - startParallel) / 1_000_000 + "ms");
    }

    /**
     * Test 3: Shared Sub-derivations - Cache effectiveness
     */
    public static void testSharedSubderivations() throws Exception {
        String program = """
            Constants: a, b, c
            Rules:
                base(a) :- .
                intermediate(X) :- base(X).
                result1(X) :- intermediate(X), base(a).
                result2(X) :- intermediate(X), base(a).
            Queries: result1(a), result2(a)
            """;

        Datalog.Program input = Parser.parseProgram(program);
        AbstractOracle oracle = new NullOracle();

        AbstractDeriver parallelDeriver = new ParallelDeriver(2);
        Map<Datalog.Atom, Boolean> results = parallelDeriver.derive(input, oracle);

        // POPRAWKA: Sprawdź oba wyniki
        Datalog.Atom result1A = new Datalog.Atom(
                new Datalog.Predicate("result1"),
                List.of(new Datalog.Constant("a"))
        );
        Datalog.Atom result2A = new Datalog.Atom(
                new Datalog.Predicate("result2"),
                List.of(new Datalog.Constant("a"))
        );

        assert results.get(result1A) : "result1(a) should be derivable";
        assert results.get(result2A) : "result2(a) should be derivable";

        System.out.println("✓ Test 3 PASSED: Shared sub-derivations");
    }

    /**
     * Test 4: Recursive Loops - Proper handling
     */
    public static void testRecursionDetection() throws Exception {
        String program = """
            Constants: a, b, c
            Rules:
                base(c) :- .
                loop(X) :- loop(a).
                result(X) :- base(X), loop(X).
            Queries: result(a), result(c)
            """;

        Datalog.Program input = Parser.parseProgram(program);
        AbstractOracle oracle = new NullOracle();

        AbstractDeriver parallelDeriver = new ParallelDeriver(2);
        Map<Datalog.Atom, Boolean> results = parallelDeriver.derive(input, oracle);

        // POPRAWKA: Dodaj asercje
        Datalog.Atom resultA = new Datalog.Atom(
                new Datalog.Predicate("result"),
                List.of(new Datalog.Constant("a"))
        );
        Datalog.Atom resultC = new Datalog.Atom(
                new Datalog.Predicate("result"),
                List.of(new Datalog.Constant("c"))
        );

        assert !results.get(resultA) : "result(a) should be false (loop unresolvable)";
        assert !results.get(resultC) : "result(c) should be false (loop(c) fails)";

        System.out.println("✓ Test 4 PASSED: Recursion detection");
    }
    /**
     * Test 5: Interrupt Handling - Graceful termination
     */
    public static void testInterruptHandling() throws Exception {
        String program = """
            Constants: a, b, c, d, e
            Rules:
                base(a) :- .
                step1(X) :- base(X).
                step2(X) :- step1(X).
                step3(X) :- step2(X).
                step4(X) :- step3(X).
                step5(X) :- step4(X).
            Queries: step5(a), step5(b), step5(c), step5(d), step5(e)
            """;

        Datalog.Program input = Parser.parseProgram(program);
        AbstractOracle oracle = new NullOracle();
        AbstractDeriver parallelDeriver = new ParallelDeriver(3);

        Thread mainThread = Thread.currentThread();

        Thread interruptThread = new Thread(() -> {
            try {
                Thread.sleep(50);
                mainThread.interrupt();
            } catch (InterruptedException e) {
                // ignore
            }
        });

        try {
            interruptThread.start();
            parallelDeriver.derive(input, oracle);
            System.out.println("✗ Test 5 FAILED: Should have thrown InterruptedException");
        } catch (InterruptedException e) {
            System.out.println("✓ Test 5 PASSED: Interrupt handling");
        } finally {
            interruptThread.join(1000);
            Thread.interrupted(); // ← WYCZYŚĆ flagę dla kolejnych testów!
        }
    }


    /**
     * Test 6: Cache Consistency - Multiple threads seeing same result
     */
    public static void testCacheConsistency() throws Exception {
        String program = """
                Constants: x, y, z
                Rules:
                    data(x) :- .
                    shared(X) :- data(X).
                    query1(X) :- shared(X).
                    query2(X) :- shared(X).
                    query3(X) :- shared(X).
                Queries: query1(x), query2(x), query3(x)
                """;

        Datalog.Program input = Parser.parseProgram(program);
        AbstractOracle oracle = new NullOracle();

        AbstractDeriver parallelDeriver = new ParallelDeriver(4);
        Map<Datalog.Atom, Boolean> results = parallelDeriver.derive(input, oracle);

        // All three queries should see same cached result for shared(x)
        for (Boolean v : results.values()) {
            assert v : "All should by derivable";
        }
        System.out.println("✓ Test 6 PASSED: Cache consistency");
    }

    /**
     * Test 7: Large Program - Stress test
     */
    public static void testLargeProgram() throws Exception {
        StringBuilder sb = new StringBuilder("Constants: ");

        // Create 100 constants
        for (int i = 0; i < 100; i++) {
            if (i > 0) sb.append(", ");
            sb.append("c").append(i);
        }

        sb.append("\nRules:\n");

        // Create rules
        for (int i = 0; i < 50; i++) {
            sb.append("  fact").append(i).append("(c").append(i).append(") :- .\n");
            sb.append("  derived").append(i).append("(X) :- fact").append(i).append("(X).\n");
        }

        sb.append("Queries: ");
        for (int i = 0; i < 50; i++) {
            if (i > 0) sb.append(", ");
            sb.append("derived").append(i).append("(c").append(i).append(")");
        }

        Datalog.Program input = Parser.parseProgram(sb.toString());
        AbstractOracle oracle = new NullOracle();

        long start = System.nanoTime();
        AbstractDeriver parallelDeriver = new ParallelDeriver(8);
        Map<Datalog.Atom, Boolean> results = parallelDeriver.derive(input, oracle);
        long end = System.nanoTime();

        // All should be derivable
        for (Boolean v : results.values()) {
            assert v : "All should by derivable";
        }
        System.out.println("✓ Test 7 PASSED: Large program (50 queries)");
        System.out.println("  Time: " + (end - start) / 1_000_000 + "ms");
    }

    /**
     * Test 8: Single Thread Mode - Should still work correctly
     */
    public static void testSingleThreadMode() throws Exception {
        String program = """
                Constants: a, b, c
                Rules:
                    p(a) :- .
                    q(X) :- p(X).
                    r(X) :- q(X).
                Queries: p(a), q(a), r(a)
                """;

        Datalog.Program input = Parser.parseProgram(program);
        AbstractOracle oracle = new NullOracle();

        AbstractDeriver parallelDeriver = new ParallelDeriver(1);
        Map<Datalog.Atom, Boolean> results = parallelDeriver.derive(input, oracle);

        // All should be derivable
        for (Boolean v : results.values()) {
            assert v : "All should by derivable";
        }
        System.out.println("✓ Test 8 PASSED: Single thread mode");
    }

    /**
     * Test 9: Zero Worker Threads (edge case) - Should become 1
     */
    public static void testZeroWorkers() throws Exception {
        String program = """
                Constants: a
                Rules:
                    p(a) :- .
                Queries: p(a)
                """;

        Datalog.Program input = Parser.parseProgram(program);
        AbstractOracle oracle = new NullOracle();

        AbstractDeriver parallelDeriver = new ParallelDeriver(0);  // Should become 1
        Map<Datalog.Atom, Boolean> results = parallelDeriver.derive(input, oracle);

        assert results.get(new Datalog.Atom(
                new Datalog.Predicate("p"),
                List.of(new Datalog.Constant("a"))
        )) : "Should be derivable";

        System.out.println("✓ Test 9 PASSED: Zero workers (converted to 1)");
    }

    public static void testFullCompatibility() throws Exception {
        String program = """
        Constants: a, b, c, d, red, blue
        Rules:
            path(a, b) :- .
            path(b, c) :- .
            path(c, d) :- .
            connected(X, Y) :- path(X, Y).
            friend(a, b) :- .
            friend(b, c) :- .
            color(a, red) :- .
            color(b, blue) :- .
        Queries: path(a, b), path(b, c), connected(a, b), connected(b, c), color(a, red), color(b, blue)
        """;

        Datalog.Program input = Parser.parseProgram(program);
        AbstractOracle oracle = new NullOracle();

        System.out.println("  Starting SimpleDeriver...");
        AbstractDeriver simple = new SimpleDeriver();
        Map<Datalog.Atom, Boolean> simpleResults = simple.derive(input, oracle);
        System.out.println("  SimpleDeriver DONE.");

        System.out.println("  Starting ParallelDeriver(1)...");
        AbstractDeriver parallel1 = new ParallelDeriver(1);
        Map<Datalog.Atom, Boolean> parallel1Results = parallel1.derive(input, oracle);
        System.out.println("  ParallelDeriver(1) DONE.");

        System.out.println("  Starting ParallelDeriver(2)...");
        AbstractDeriver parallel2 = new ParallelDeriver(2);
        Map<Datalog.Atom, Boolean> parallel2Results = parallel2.derive(input, oracle);
        System.out.println("  ParallelDeriver(2) DONE.");

        System.out.println("  Starting ParallelDeriver(4)...");
        AbstractDeriver parallel4 = new ParallelDeriver(4);
        Map<Datalog.Atom, Boolean> parallel4Results = parallel4.derive(input, oracle);
        System.out.println("  ParallelDeriver(4) DONE.");

        assert simpleResults.equals(parallel1Results) : "1 worker should match";
        assert simpleResults.equals(parallel2Results) : "2 workers should match";
        assert simpleResults.equals(parallel4Results) : "4 workers should match";

        System.out.println("✓ Test 10 PASSED: Full compatibility with SimpleDeriver");
    }


    /**
     * Main test runner
     */
    public static void main(String[] args) throws Exception {
        System.out.println("=".repeat(60));
        System.out.println("ParallelDeriver Comprehensive Test Suite");
        System.out.println("=".repeat(60));
        System.out.println();

        try {

            testSingleQuery();
            testIndependentQueries();
            testSharedSubderivations();
            testRecursionDetection();
            // Skip interrupt test in automated runs (it takes time)
            testInterruptHandling();
            testCacheConsistency();
            testLargeProgram();
            testSingleThreadMode();
            testZeroWorkers();
            testFullCompatibility();


            System.out.println();
            System.out.println("=".repeat(60));
            System.out.println("✓ ALL TESTS PASSED!");
            System.out.println("=".repeat(60));
        } catch (Exception e) {
            System.err.println("✗ TEST FAILED");
            e.printStackTrace();
            System.exit(1);
        }
    }
}
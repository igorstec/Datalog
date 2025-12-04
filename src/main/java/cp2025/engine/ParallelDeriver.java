package cp2025.engine;

import java.util.*;
import java.util.concurrent.*;

import cp2025.engine.Datalog.Atom;
import cp2025.engine.Datalog.Constant;
import cp2025.engine.Datalog.Predicate;
import cp2025.engine.Datalog.Program;
import cp2025.engine.Datalog.Rule;
import cp2025.engine.Datalog.Variable;

public class ParallelDeriver implements AbstractDeriver {

    private final int numWorkers;

    public ParallelDeriver(int numWorkers) { this.numWorkers = numWorkers; }

    @Override
    public Map<Atom, Boolean> derive(Program input, AbstractOracle oracle)
            throws InterruptedException {
        ParallelDeriverState state = new ParallelDeriverState(input, oracle, numWorkers);
        return state.deriveAllQueries();
    }

    private static class ParallelDeriverState {

        private final Program input;
        private final AbstractOracle oracle;
        private final Map<Predicate, List<Rule>> rulesByPredicate;

        private final ConcurrentHashMap<Atom, DerivationResult> resultCache = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<Atom, Thread> computingThread = new ConcurrentHashMap<>();

        private final ExecutorService executorService;
        private volatile boolean globalInterrupted = false;

        private static final class DerivationResult {
            final boolean derivable;
            final Set<Atom> nonDerivableStatements;

            DerivationResult(boolean derivable, Set<Atom> nonDerivableStatements) {
                this.derivable = derivable;
                this.nonDerivableStatements = nonDerivableStatements;
            }
        }

        ParallelDeriverState(Program input, AbstractOracle oracle, int numWorkers) {
            this.input = input;
            this.oracle = oracle;
            int workers = numWorkers <= 0 ? 1 : numWorkers;

            this.rulesByPredicate = buildRulesByPredicate(input.rules());
            this.executorService = Executors.newFixedThreadPool(workers, r -> {
                Thread t = new Thread(r);
                t.setDaemon(false);
                return t;
            });
        }

        private static Map<Predicate, List<Rule>> buildRulesByPredicate(List<Rule> rules) {
            Map<Predicate, List<Rule>> map = new HashMap<>();
            for (Rule rule : rules) {
                Predicate p = rule.head().predicate();
                map.computeIfAbsent(p, k -> new ArrayList<>()).add(rule);
            }
            return map;
        }

        Map<Atom, Boolean> deriveAllQueries() throws InterruptedException {
            List<Atom> queries = input.queries();
            Map<Atom, Boolean> results = new HashMap<>();

            List<Future<DerivationResult>> futures = new ArrayList<>();
            List<Atom> queryOrder = new ArrayList<>(queries);

            for (Atom query : queryOrder) {
                Future<DerivationResult> f = executorService.submit(() -> {
                    Set<Atom> inProgress = new HashSet<>();
                    return deriveStatement(query, inProgress);
                });
                futures.add(f);
            }

            try {
                for (int i = 0; i < queryOrder.size(); i++) {
                    Atom query = queryOrder.get(i);
                    Future<DerivationResult> f = futures.get(i);
                    DerivationResult r;
                    try {
                        r = f.get();
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause();
                        if (cause instanceof InterruptedException ie) {
                            throw ie;
                        }
                        throw new RuntimeException(cause);
                    }
                    results.put(query, r.derivable);
                }
            } finally {
                globalInterrupted = true;
                executorService.shutdownNow();
            }

            return results;
        }

        private void notifyOtherThreads(Atom statement) {
            Thread other = computingThread.get(statement);
            if (other != null && other != Thread.currentThread()) {
                other.interrupt();
            }
        }

        private DerivationResult deriveStatement(Atom goal, Set<Atom> inProgress)
                throws InterruptedException {

            // Obsługa przerwania
            if (Thread.interrupted()) {
                if (globalInterrupted) {
                    throw new InterruptedException(); // globalne
                }
                // Lokalne przerwanie
                DerivationResult cachedInterupt = resultCache.get(goal);
                if (cachedInterupt != null) {
                    return cachedInterupt;
                }
            }

            // 1. Cache
            DerivationResult cached = resultCache.get(goal);
            if (cached != null) {
                return cached;
            }

            // 2. Oracle
            if (oracle.isCalculatable(goal.predicate())) {
                computingThread.put(goal, Thread.currentThread());

                try {
                    boolean res = oracle.calculate(goal);
                    DerivationResult r = new DerivationResult(res, Set.of());
                    resultCache.put(goal, r);

                    // Powiadamiam inne wątki czekające na ten wynik
                    notifyOtherThreads(goal);

                    return r;
                } catch (InterruptedException e) {
                    // Przerwano calculate() sprawdzam cache
                    DerivationResult cachedInterrupt = resultCache.get(goal);
                    if (cachedInterrupt != null) {
                        // Używam wyniku z cache (inny wątek nas przerwał i dał wynik)
                        return cachedInterrupt;
                    }

                    // Jeśli nie ma w cache, to globalne przerwanie
                    Thread.currentThread().interrupt();
                    throw e;
                } finally {
                    computingThread.remove(goal);
                }
            }

            // 3. Cykl lokalny
            if (inProgress.contains(goal)) {
                return new DerivationResult(false, Set.of(goal));
            }

            // 4. Rekurencja (Datalog) - tutaj rejestruje
            inProgress.add(goal);
            computingThread.put(goal, Thread.currentThread());

            try {
                DerivationResult result = deriveNewStatement(goal, inProgress);

                inProgress.remove(goal);
                computingThread.remove(goal);

                // Cache TRUE
                if (result.derivable) {
                    resultCache.put(goal, new DerivationResult(true, Set.of()));
                    notifyOtherThreads(goal);
                } else {
                    // Cache FALSE dla korzenia
                    if (inProgress.isEmpty()) {
                        for (Atom failed : result.nonDerivableStatements) {
                            resultCache.put(failed, new DerivationResult(false, Set.of()));
                            notifyOtherThreads(failed);
                        }
                    }
                }

                return result;
            } catch (InterruptedException e) {
                computingThread.remove(goal);
                inProgress.remove(goal);
                Thread.currentThread().interrupt();
                throw e;
            }
        }

        private DerivationResult deriveNewStatement(Atom goal, Set<Atom> inProgress)
                throws InterruptedException {

            List<Rule> rules = rulesByPredicate.get(goal.predicate());
            if (rules == null) {
                return new DerivationResult(false, Set.of(goal));
            }

            Set<Atom> failedStatements = new HashSet<>();

            for (Rule rule : rules) {
                // Sprawdzam przerwanie
                if (Thread.interrupted()) {
                    if (globalInterrupted) {
                        throw new InterruptedException(); // globalne
                    }
                    DerivationResult cachedInterrupt = resultCache.get(goal);
                    if (cachedInterrupt != null) {
                        return cachedInterrupt;
                    }
                }

                Optional<List<Atom>> partiallyAssignedBody = Unifier.unify(rule, goal);
                if (partiallyAssignedBody.isEmpty()) {
                    continue;
                }

                List<Atom> bodyTemplate = partiallyAssignedBody.get();
                List<Variable> variables = Datalog.getVariables(bodyTemplate);
                FunctionGenerator<Variable, Constant> iterator = new FunctionGenerator<>(variables,
                        input.constants());

                for (Map<Variable, Constant> assignment : iterator) {
                    List<Atom> assignedBody = Unifier.applyAssignment(bodyTemplate, assignment);
                    DerivationResult result = deriveBody(assignedBody, inProgress);
                    if (result.derivable) {
                        return new DerivationResult(true, Set.of());
                    }
                    failedStatements.addAll(result.nonDerivableStatements);
                }
            }

            failedStatements.add(goal);
            return new DerivationResult(false, failedStatements);
        }

        private DerivationResult deriveBody(List<Atom> body, Set<Atom> inProgress)
                throws InterruptedException {
            for (Atom s : body) {
                DerivationResult result = deriveStatement(s, inProgress);
                if (!result.derivable) {
                    return new DerivationResult(false, result.nonDerivableStatements);
                }
            }
            return new DerivationResult(true, Set.of());
        }
    }
}

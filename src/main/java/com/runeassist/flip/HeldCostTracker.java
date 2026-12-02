package com.runeassist.flip;

import com.google.gson.Gson;
import com.runeassist.flip.controller.Persistance;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.client.config.ConfigManager;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Singleton
public class HeldCostTracker
{
    private static final String GROUP = "runeassistflip";
    private static final String KEY_PREFIX = "heldcost_";
    private static final String BANK_PREFIX = "heldbank_";

    @Inject private ConfigManager configManager;
    @Inject private Gson gson;

    private final Map<String, HeldCostLots.Account> accounts = new HashMap<>();

    private synchronized HeldCostLots.Account account(String displayName)
    {
        String key = Persistance.hashDisplayName(displayName == null ? "" : displayName);
        return accounts.computeIfAbsent(key, k -> new HeldCostLots.Account());
    }

    public synchronized void onOffer(String displayName, int slot, GrandExchangeOfferState state, int itemId,
                                     long price, int totalQty, int qtySold, long spent)
    {
        HeldCostLots.Account acc = account(displayName);
        ensureLoaded(displayName, acc);
        if (state == null) return;
        if (state == GrandExchangeOfferState.EMPTY)
        {
            if (acc.slots.remove(slot) != null) save(displayName, acc);
            return;
        }
        if (itemId <= 0) return;
        boolean buy = state == GrandExchangeOfferState.BUYING || state == GrandExchangeOfferState.BOUGHT
            || state == GrandExchangeOfferState.CANCELLED_BUY;

        HeldCostLots.Slot prev = acc.slots.get(slot);
        int baseQty = 0; long baseSpent = 0;
        boolean sameInstance = prev != null && prev.itemId == itemId && prev.buy == buy
            && qtySold >= prev.qty && spent >= prev.spent;
        if (sameInstance)
        {
            baseQty = prev.qty; baseSpent = prev.spent;
        }
        int dQty = qtySold - baseQty;
        long dSpent = spent - baseSpent;
        long now = System.currentTimeMillis();
        long listed = sameInstance && prev.listedMs > 0L ? prev.listedMs : now;
        acc.slots.put(slot, new HeldCostLots.Slot(itemId, buy, qtySold, spent, listed));

        if (dQty > 0)
        {
            long unit = dSpent > 0 ? Math.max(1, dSpent / dQty) : price;
            if (buy) HeldCostLots.addLot(acc, itemId, dQty, unit);
            else HeldCostLots.consumeSell(acc, itemId, dQty);
            acc.heldRevision++;
        }
        save(displayName, acc);
    }

    public synchronized void addManualLot(String displayName, int itemId, int qty, long unitCost)
    {
        if (itemId <= 0 || qty <= 0 || unitCost < 0) return;
        HeldCostLots.Account acc = account(displayName);
        ensureLoaded(displayName, acc);
        HeldCostLots.addLot(acc, itemId, qty, unitCost);
        acc.heldRevision++;
        save(displayName, acc);
    }

    public synchronized int removeLots(String displayName, int itemId, int qty)
    {
        if (itemId <= 0) return 0;
        HeldCostLots.Account acc = account(displayName);
        ensureLoaded(displayName, acc);
        int before = HeldCostLots.heldQty(acc, itemId);
        if (before <= 0) return 0;
        if (qty <= 0) acc.positions.remove(itemId);
        else HeldCostLots.consumeSell(acc, itemId, qty);
        int removed = before - HeldCostLots.heldQty(acc, itemId);
        if (removed > 0) acc.heldRevision++;
        save(displayName, acc);
        return removed;
    }

    public synchronized int clearLots(String displayName)
    {
        HeldCostLots.Account acc = account(displayName);
        ensureLoaded(displayName, acc);
        int removed = 0;
        for (Deque<HeldCostLots.Lot> lots : acc.positions.values())
        {
            for (HeldCostLots.Lot l : lots) removed += l.qty;
        }
        acc.positions.clear();
        if (removed > 0) acc.heldRevision++;
        save(displayName, acc);
        return removed;
    }

    public synchronized void replaceServerHeld(String displayName, Map<Integer, long[]> held)
    {
        HeldCostLots.Account acc = account(displayName);
        ensureLoaded(displayName, acc);
        replaceServerHeld(displayName, acc, held);
    }

    public synchronized boolean replaceServerHeldIfUnchanged(
        String displayName, Map<Integer, long[]> held, long expectedRevision)
    {
        HeldCostLots.Account acc = account(displayName);
        ensureLoaded(displayName, acc);
        if (expectedRevision < 0L || acc.heldRevision != expectedRevision) return false;
        replaceServerHeld(displayName, acc, held);
        return true;
    }

    public synchronized long heldRevision(String displayName)
    {
        HeldCostLots.Account acc = account(displayName);
        ensureLoaded(displayName, acc);
        return acc.heldRevision;
    }

    private void replaceServerHeld(
        String displayName, HeldCostLots.Account acc, Map<Integer, long[]> held)
    {
        acc.positions.clear();
        if (held != null)
        {
            for (Map.Entry<Integer, long[]> e : held.entrySet())
            {
                if (e.getKey() == null || e.getKey() <= 0 || e.getValue() == null || e.getValue().length < 2)
                {
                    continue;
                }
                int qty = (int) e.getValue()[0];
                long unit = e.getValue()[1];
                if (qty <= 0 || unit < 0) continue;
                Deque<HeldCostLots.Lot> q = new ArrayDeque<>();
                q.add(new HeldCostLots.Lot(qty, unit));
                acc.positions.put(e.getKey(), q);
            }
        }
        acc.heldRevision++;
        save(displayName, acc);
    }

    public synchronized Map<Integer, long[]> held(String displayName)
    {
        HeldCostLots.Account acc = account(displayName);
        ensureLoaded(displayName, acc);
        return HeldCostLots.summarize(acc);
    }

    public synchronized long listedMs(String displayName, int slot, int itemId)
    {
        if (itemId <= 0) return 0L;
        HeldCostLots.Account acc = account(displayName);
        ensureLoaded(displayName, acc);
        HeldCostLots.Slot s = acc.slots.get(slot);
        return s == null || s.itemId != itemId ? 0L : s.listedMs;
    }

    @SuppressWarnings("unchecked")
    private void ensureLoaded(String displayName, HeldCostLots.Account acc)
    {
        if (acc.loaded) return;
        acc.loaded = true;
        try
        {
            String json = configManager.getConfiguration(GROUP, configKey(displayName));
            if (json == null || json.isEmpty()) return;
            @SuppressWarnings("unchecked")
            Map<String, Object> saved = (Map<String, Object>) gson.fromJson(json, Map.class);
            if (saved == null) return;
            Map<String, Object> pos = (Map<String, Object>) saved.get("positions");
            if (pos != null) for (Map.Entry<String, Object> e : pos.entrySet())
            {
                Deque<HeldCostLots.Lot> q = new ArrayDeque<>();
                for (Object o : (List<Object>) e.getValue())
                {
                    List<Object> a = (List<Object>) o;
                    q.add(new HeldCostLots.Lot(((Number) a.get(0)).intValue(), ((Number) a.get(1)).longValue()));
                }
                acc.positions.put(Integer.parseInt(e.getKey()), q);
            }
            Map<String, Object> sl = (Map<String, Object>) saved.get("slots");
            if (sl != null) for (Map.Entry<String, Object> e : sl.entrySet())
            {
                List<Object> a = (List<Object>) e.getValue();
                acc.slots.put(Integer.parseInt(e.getKey()), new HeldCostLots.Slot(((Number) a.get(0)).intValue(),
                    Boolean.TRUE.equals(a.get(1)), ((Number) a.get(2)).intValue(), ((Number) a.get(3)).longValue(),
                    a.size() > 4 ? ((Number) a.get(4)).longValue() : 0L));
            }
        }
        catch (Exception e) { log.warn("held-cost load failed: {}", e.getMessage()); }
    }

    private void save(String displayName, HeldCostLots.Account acc)
    {
        try
        {
            Map<String, Object> out = new LinkedHashMap<>();
            Map<String, Object> pos = new LinkedHashMap<>();
            for (Map.Entry<Integer, Deque<HeldCostLots.Lot>> e : acc.positions.entrySet())
            {
                List<long[]> list = new ArrayList<>();
                for (HeldCostLots.Lot l : e.getValue()) list.add(new long[]{ l.qty, l.unit });
                if (!list.isEmpty()) pos.put(String.valueOf(e.getKey()), list);
            }
            out.put("positions", pos);
            Map<String, Object> sl = new LinkedHashMap<>();
            for (Map.Entry<Integer, HeldCostLots.Slot> e : acc.slots.entrySet())
            {
                HeldCostLots.Slot s = e.getValue();
                sl.put(String.valueOf(e.getKey()), new Object[]{ s.itemId, s.buy, s.qty, s.spent, s.listedMs });
            }
            out.put("slots", sl);
            configManager.setConfiguration(GROUP, configKey(displayName), gson.toJson(out));
        }
        catch (Exception e) { log.warn("held-cost save failed", e); }
    }

    public void rememberBank(String displayName, Map<Integer, Long> bank)
    {
        if (displayName == null || displayName.isEmpty() || bank == null || configManager == null) return;
        String key = BANK_PREFIX + Persistance.hashDisplayName(displayName);
        String out = encodeBank(held(displayName).keySet(), bank);
        if (!out.equals(configManager.getConfiguration(GROUP, key))) configManager.setConfiguration(GROUP, key, out);
    }

    public Map<Integer, Long> lastSeenBank(String displayName)
    {
        if (displayName == null || displayName.isEmpty() || configManager == null) return null;
        return decodeBank(configManager.getConfiguration(GROUP, BANK_PREFIX + Persistance.hashDisplayName(displayName)));
    }

    static String encodeBank(Iterable<Integer> held, Map<Integer, Long> bank)
    {
        StringBuilder out = new StringBuilder("1");
        for (Integer id : held)
        {
            Long qty = bank.get(id);
            if (qty != null && qty > 0) out.append(',').append(id).append(':').append(qty);
        }
        return out.toString();
    }

    static Map<Integer, Long> decodeBank(String saved)
    {
        if (saved == null || !saved.startsWith("1")) return null;
        Map<Integer, Long> bank = new HashMap<>();
        for (String part : saved.substring(1).split(","))
        {
            int at = part.indexOf(':');
            if (at > 0) try { bank.put(Integer.parseInt(part.substring(0, at)), Long.parseLong(part.substring(at + 1))); }
            catch (NumberFormatException ignored) { }
        }
        return bank;
    }

    private static String configKey(String displayName)
    {
        return KEY_PREFIX + Persistance.hashDisplayName(displayName == null ? "" : displayName);
    }

}

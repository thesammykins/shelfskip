use super::{watchlist::watchlist_guid, *};
use reqwest::{blocking::Client, redirect::Policy};

const USER_AGENT: &str = "Shelfskip/1.0 (https://github.com/thesammykins/shelfskip)";
const WIKIPEDIA: &str = "https://en.wikipedia.org/w/api.php";
const WIKIDATA: &str = "https://query.wikidata.org/sparql";
const COMMON: &str = "a an the and or not of to in on at by for from with into out up over about after before while when where then than is are be been was were has have had do does can't doesn't isn't get gets who that which his her their its he she they it them him as but no only being one two film movie show series";

#[derive(Clone)]
pub struct DescribeMatch {
    pub title: String,
    pub local: Option<Item>,
    key: String,
    scope: String,
}

fn terms(words: &str) -> String {
    let mut seen = HashSet::new();
    let lower = words.to_lowercase();
    let mut query = String::new();
    for word in lower.split(|c: char| !c.is_alphanumeric() && c != '\'') {
        if word.chars().count() < 2
            || COMMON.split_whitespace().any(|s| s == word)
            || !seen.insert(word)
        {
            continue;
        }
        if query.chars().count() + if query.is_empty() { 0 } else { 4 } + word.chars().count() > 240
        {
            break;
        }
        if !query.is_empty() {
            query.push_str(" OR ");
        }
        query.push_str(word);
    }
    query
}

fn public_json(req: RequestBuilder) -> Result<Value> {
    let body = read_json(send(req)?, 2 * 1024 * 1024)?;
    ensure!(body.is_object() && body["error"].is_null(), "Lookup failed");
    Ok(body)
}

fn candidates(query: &str, check: &impl Fn() -> Result<()>) -> Result<Vec<(String, Option<bool>)>> {
    let web = Client::builder()
        .user_agent(USER_AGENT)
        .redirect(Policy::none())
        .timeout(Duration::from_secs(7))
        .build()?;
    let search = format!("{query} hastemplate:\"Infobox film|Infobox television\"");
    check()?;
    let data = public_json(web.get(WIKIPEDIA).query(&[
        ("action", "query"),
        ("format", "json"),
        ("formatversion", "2"),
        ("generator", "search"),
        ("gsrsearch", search.as_str()),
        ("gsrlimit", "50"),
        ("prop", "pageprops"),
        ("ppprop", "wikibase_item"),
    ]))?;
    let mut pages: Vec<_> = rows(&data["query"], "pages").iter().take(50).collect();
    pages.sort_by_key(|page| page["index"].as_u64().unwrap_or(u64::MAX));
    let mut seen = HashSet::new();
    let items: Vec<_> = pages
        .iter()
        .filter_map(|page| page["pageprops"]["wikibase_item"].as_str())
        .filter(|id| {
            id.strip_prefix('Q').is_some_and(|n| {
                !n.is_empty() && n.len() <= 18 && n.bytes().all(|b| b.is_ascii_digit())
            }) && seen.insert(*id)
        })
        .collect();
    if items.is_empty() {
        return Ok(Vec::new());
    }
    let values = items
        .iter()
        .map(|id| format!("wd:{id}"))
        .collect::<Vec<_>>()
        .join(" ");
    let sparql = format!(
        "SELECT ?item ?imdb ?film ?series ?links WHERE {{ VALUES ?item {{ {values} }} ?item wdt:P345 ?imdb ; wikibase:sitelinks ?links . OPTIONAL {{ ?item wdt:P4947 ?film }} OPTIONAL {{ ?item wdt:P4983 ?series }} }}"
    );
    check()?;
    let data = public_json(
        web.get(WIKIDATA)
            .query(&[("query", sparql.as_str()), ("format", "json")]),
    )?;
    let value = |row: &Value, key: &str| row[key]["value"].as_str().map(str::to_owned);
    let known: HashMap<_, _> = rows(&data["results"], "bindings")
        .iter()
        .filter_map(|row| {
            let item = value(row, "item")?;
            Some((item.rsplit('/').next()?.to_owned(), row))
        })
        .collect();
    let mut ranked: Vec<_> = items
        .into_iter()
        .enumerate()
        .filter_map(|(rank, id)| {
            let row = known.get(id)?;
            let imdb = value(row, "imdb")?;
            if !imdb.strip_prefix("tt").is_some_and(|n| {
                (7..=12).contains(&n.len()) && n.bytes().all(|b| b.is_ascii_digit())
            }) {
                return None;
            }
            let film = value(row, "film").is_some();
            let series = value(row, "series").is_some();
            let score = value(row, "links")
                .and_then(|n| n.parse::<u64>().ok())
                .unwrap_or(0) as f64
                / (rank + 20) as f64;
            Some((score, imdb, (film != series).then_some(series)))
        })
        .collect();
    ranked.sort_by(|a, b| b.0.total_cmp(&a.0));
    let mut seen = HashSet::new();
    Ok(ranked
        .into_iter()
        .filter_map(|(_, imdb, series)| seen.insert(imdb.clone()).then_some((imdb, series)))
        .take(8)
        .collect())
}

impl Server {
    fn describe_account(&self) -> Result<&Account> {
        let (account, identity) = self.watchlist_identity()?;
        ensure!(
            identity["restricted"] == false,
            "Describe is unavailable for this Plex viewer"
        );
        Ok(account)
    }

    pub fn may_describe(&self) -> bool {
        self.describe_account().is_ok()
    }

    /// Call only after the viewer has consented and explicitly chosen Find.
    pub fn describe(
        &self,
        description: &str,
        check: impl Fn() -> Result<()>,
    ) -> Result<Vec<DescribeMatch>> {
        check()?;
        let account = self.describe_account()?;
        let description: String = description.chars().take(200).collect();
        let query = terms(&description);
        if query.is_empty() {
            return Ok(Vec::new());
        }
        let scope = self.scope();
        let candidates = candidates(&query, &check)?;
        let mut matches = Vec::new();
        let mut keys = HashSet::new();
        for (imdb, series) in candidates {
            for (kind, is_show) in [("1", false), ("2", true)] {
                if series.is_some_and(|show| show != is_show) {
                    continue;
                }
                check()?;
                let guid = format!("imdb://{imdb}");
                let result = json(
                    self.discover(account, Method::GET, "library/metadata/matches")?
                        .query(&[("type", kind), ("guid", guid.as_str())]),
                )?;
                let Some(row) = rows(&result["MediaContainer"], "Metadata").first() else {
                    continue;
                };
                let Some((guid, key)) = watchlist_guid(row) else {
                    continue;
                };
                if (row["type"] == "show") != is_show {
                    continue;
                }
                if let Some(title) = row["title"]
                    .as_str()
                    .filter(|title| !title.trim().is_empty())
                    && keys.insert(key.to_owned())
                {
                    matches.push((guid.to_owned(), key.to_owned(), title.to_owned()));
                }
                break;
            }
            if matches.len() == 5 {
                break;
            }
        }
        let guids: Vec<_> = matches.iter().map(|(guid, _, _)| guid.clone()).collect();
        check()?;
        let mut local = self.playable_guids(&guids)?;
        Ok(matches
            .into_iter()
            .map(|(guid, key, title)| DescribeMatch {
                local: local.remove(&guid),
                title,
                key,
                scope: scope.clone(),
            })
            .collect())
    }

    pub fn save_described(&self, title: &DescribeMatch) -> Result<()> {
        ensure!(self.scope() == title.scope, RequestError::ViewerChanged);
        let account = self.describe_account()?;
        self.change_watchlist(account, &title.key, true)
    }
}

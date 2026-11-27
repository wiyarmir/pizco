# corpus-v1 ingredients

The canonical ingredient names and groups that `excludesIngredients` may name (M4.3 spec §1.3).
Written before any corpus task and pinned with the corpus. Matching is canonical: a recipe
contains an ingredient when one of its catalogue ingredient strings maps to that canonical name,
never by substring.

## Catalogue ingredients

Every distinct `Ingredient.name` in `recipes-v1`, once. Variants of one ingredient (plural forms,
cuts) share a canonical name; distinct products keep their own.

| catalogue ingredient | canonical |
|---|---|
| arborio rice | arborio rice |
| avocado | avocado |
| basil | basil |
| basil pesto | basil pesto |
| bell pepper | bell pepper |
| bell peppers | bell pepper |
| black beans | black beans |
| breadcrumbs | breadcrumbs |
| broccoli | broccoli |
| brown sugar | brown sugar |
| butter | butter |
| carrot | carrot |
| celery | celery |
| cheddar | cheddar |
| chicken breast | chicken |
| chicken thighs | chicken |
| chickpeas | chickpeas |
| chili | chili |
| chili flakes | chili flakes |
| chili powder | chili powder |
| ciabatta | ciabatta |
| cilantro | cilantro |
| coconut milk | coconut milk |
| corn | corn |
| corn tortillas | corn tortillas |
| cream | cream |
| cucumber | cucumber |
| cumin | cumin |
| curry powder | curry powder |
| egg | egg |
| eggplant | eggplant |
| eggs | egg |
| feta | feta |
| firm tofu | tofu |
| fish sauce | fish sauce |
| garlic | garlic |
| ginger | ginger |
| ground beef | ground beef |
| ground turkey | ground turkey |
| herbes de Provence | herbes de Provence |
| hummus | hummus |
| lemon | lemon |
| lettuce | lettuce |
| lime | lime |
| linguine | linguine |
| mirin | mirin |
| mozzarella | mozzarella |
| mushrooms | mushroom |
| olive oil | olive oil |
| olives | olives |
| onion | onion |
| paprika | paprika |
| parmesan | parmesan |
| parsley | parsley |
| pasta | pasta |
| peas | peas |
| pizza dough | pizza dough |
| pork loin | pork |
| quinoa | quinoa |
| red lentils | lentils |
| red onion | red onion |
| rice | rice |
| salmon fillets | salmon |
| salsa | salsa |
| shrimp | shrimp |
| sourdough bread | sourdough bread |
| soy sauce | soy sauce |
| spaghetti | spaghetti |
| spinach | spinach |
| taco seasoning | taco seasoning |
| thai basil | thai basil |
| tomato | tomato |
| tomato passata | tomato passata |
| tomato sauce | tomato sauce |
| tomatoes | tomato |
| tortilla wraps | tortilla wraps |
| vegetable stock | vegetable stock |
| white wine | white wine |
| zucchini | zucchini |

## Groups

A request may name a group instead of a canonical name; the group excludes all of its members.
Every member is a canonical name from the table above. `nuts` is absent by design: `recipes-v1`
does not expose enough to support a nut-free claim, so no task asks for one.

| group | canonical members |
|---|---|
| fish | salmon, shrimp, fish sauce |
| seafood | salmon, shrimp |
| mushrooms | mushroom |
| meat | chicken, ground beef, ground turkey, pork |
| poultry | chicken, ground turkey |
| cheese | mozzarella, parmesan, feta, cheddar |

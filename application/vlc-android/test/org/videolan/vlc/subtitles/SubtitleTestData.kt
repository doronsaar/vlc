package org.videolan.vlc.subtitles

import java.io.File
import kotlin.random.Random

/** Natural dialogue lines: en|he|es|pt|fr|de|ko */
private val LINES = """
Where have you been all night?|איפה היית כל הלילה?|¿Dónde has estado toda la noche?|Onde você esteve a noite toda?|Où étais-tu toute la nuit ?|Wo warst du die ganze Nacht?|밤새 어디 있었어?
I was looking for my brother.|חיפשתי את אח שלי.|Estaba buscando a mi hermano.|Estava procurando meu irmão.|Je cherchais mon frère.|Ich habe meinen Bruder gesucht.|형을 찾고 있었어요.
The police are waiting outside.|המשטרה מחכה בחוץ.|La policía está esperando afuera.|A polícia está esperando lá fora.|La police attend dehors.|Die Polizei wartet draußen.|경찰이 밖에서 기다리고 있어.
Don't open that door!|אל תפתח את הדלת הזאת!|¡No abras esa puerta!|Não abra essa porta!|N'ouvre pas cette porte !|Mach die Tür nicht auf!|그 문 열지 마!
He told me the truth about the money.|הוא סיפר לי את האמת על הכסף.|Me dijo la verdad sobre el dinero.|Ele me contou a verdade sobre o dinheiro.|Il m'a dit la vérité sur l'argent.|Er hat mir die Wahrheit über das Geld gesagt.|그가 돈에 대한 진실을 말해줬어.
Thank you, doctor. How is my daughter?|תודה, דוקטור. מה שלום הבת שלי?|Gracias, doctor. ¿Cómo está mi hija?|Obrigado, doutor. Como está minha filha?|Merci, docteur. Comment va ma fille ?|Danke, Doktor. Wie geht es meiner Tochter?|고마워요, 선생님. 제 딸은 어때요?
She lost a lot of blood, but she's alive.|היא איבדה הרבה דם, אבל היא חיה.|Perdió mucha sangre, pero está viva.|Ela perdeu muito sangue, mas está viva.|Elle a perdu beaucoup de sang, mais elle est vivante.|Sie hat viel Blut verloren, aber sie lebt.|피를 많이 흘렸지만 살아 있어요.
We need a new plan before morning.|אנחנו צריכים תוכנית חדשה לפני הבוקר.|Necesitamos un plan nuevo antes de la mañana.|Precisamos de um novo plano antes do amanhecer.|Il nous faut un nouveau plan avant le matin.|Wir brauchen einen neuen Plan vor dem Morgen.|아침이 되기 전에 새로운 계획이 필요해.
Put the gun on the table.|שים את האקדח על השולחן.|Pon el arma en la mesa.|Coloque a arma na mesa.|Pose ton arme sur la table.|Leg die Waffe auf den Tisch.|총을 테이블 위에 내려놔.
I never wanted to hurt you.|אף פעם לא רציתי לפגוע בך.|Nunca quise hacerte daño.|Eu nunca quis te machucar.|Je n'ai jamais voulu te faire de mal.|Ich wollte dir nie wehtun.|널 다치게 하고 싶지 않았어.
My father died in the war.|אבא שלי מת במלחמה.|Mi padre murió en la guerra.|Meu pai morreu na guerra.|Mon père est mort à la guerre.|Mein Vater ist im Krieg gestorben.|아버지는 전쟁에서 돌아가셨어.
Do you want some coffee?|רוצה קצת קפה?|¿Quieres un café?|Quer um café?|Tu veux du café ?|Willst du einen Kaffee?|커피 마실래?
Hurry up, the train leaves in five minutes.|תזדרז, הרכבת יוצאת בעוד חמש דקות.|Date prisa, el tren sale en cinco minutos.|Depressa, o trem sai em cinco minutos.|Dépêche-toi, le train part dans cinq minutes.|Beeil dich, der Zug fährt in fünf Minuten.|서둘러, 기차가 오 분 후에 떠나.
Nobody knows his real name.|אף אחד לא יודע מה השם האמיתי שלו.|Nadie sabe su verdadero nombre.|Ninguém sabe o nome verdadeiro dele.|Personne ne connaît son vrai nom.|Niemand kennt seinen echten Namen.|아무도 그의 진짜 이름을 몰라.
I love this old house.|אני אוהב את הבית הישן הזה.|Me encanta esta casa vieja.|Eu adoro esta casa velha.|J'adore cette vieille maison.|Ich liebe dieses alte Haus.|난 이 오래된 집이 정말 좋아.
Are you hungry? There's food in the kitchen.|אתה רעב? יש אוכל במטבח.|¿Tienes hambre? Hay comida en la cocina.|Está com fome? Tem comida na cozinha.|Tu as faim ? Il y a à manger dans la cuisine.|Hast du Hunger? In der Küche ist Essen.|배고파? 부엌에 음식이 있어.
Call me when you get to the hospital.|תתקשר אליי כשתגיע לבית החולים.|Llámame cuando llegues al hospital.|Me ligue quando chegar ao hospital.|Appelle-moi quand tu arrives à l'hôpital.|Ruf mich an, wenn du im Krankenhaus bist.|병원에 도착하면 전화해.
The king wants to see you, captain.|המלך רוצה לראות אותך, קפטן.|El rey quiere verlo, capitán.|O rei quer vê-lo, capitão.|Le roi veut vous voir, capitaine.|Der König will Sie sehen, Captain.|왕께서 보고 싶어 하십니다, 대위.
It was a mistake. I'm sorry.|זו הייתה טעות. אני מצטער.|Fue un error. Lo siento.|Foi um erro. Desculpe.|C'était une erreur. Je suis désolé.|Es war ein Fehler. Es tut mir leid.|실수였어요. 미안해요.
Listen to me. We have to go now.|תקשיב לי. אנחנו חייבים ללכת עכשיו.|Escúchame. Tenemos que irnos ahora.|Me escute. Temos que ir agora.|Écoute-moi. On doit partir maintenant.|Hör mir zu. Wir müssen jetzt gehen.|내 말 들어. 지금 가야 해.
Two men came to my office yesterday.|שני גברים באו למשרד שלי אתמול.|Dos hombres vinieron a mi oficina ayer.|Dois homens vieram ao meu escritório ontem.|Deux hommes sont venus à mon bureau hier.|Gestern kamen zwei Männer in mein Büro.|어제 두 남자가 내 사무실에 왔어.
Why didn't you tell your wife?|למה לא סיפרת לאשתך?|¿Por qué no se lo dijiste a tu esposa?|Por que não contou à sua esposa?|Pourquoi tu ne l'as pas dit à ta femme ?|Warum hast du es deiner Frau nicht gesagt?|왜 아내한테 말하지 않았어?
The whole city is without water.|כל העיר בלי מים.|Toda la ciudad está sin agua.|A cidade inteira está sem água.|Toute la ville est sans eau.|Die ganze Stadt ist ohne Wasser.|도시 전체에 물이 안 나와.
I can't sleep, I had a bad dream.|אני לא יכול לישון, היה לי חלום רע.|No puedo dormir, tuve una pesadilla.|Não consigo dormir, tive um sonho ruim.|Je n'arrive pas à dormir, j'ai fait un mauvais rêve.|Ich kann nicht schlafen, ich hatte einen schlimmen Traum.|잠이 안 와, 나쁜 꿈을 꿨어.
You were a good friend to my mother.|היית חבר טוב של אמא שלי.|Fuiste un buen amigo de mi madre.|Você foi um bom amigo da minha mãe.|Tu étais un bon ami de ma mère.|Du warst meiner Mutter ein guter Freund.|넌 우리 어머니의 좋은 친구였어.
Turn off the light and be quiet.|תכבה את האור ותהיה בשקט.|Apaga la luz y guarda silencio.|Apague a luz e fique quieto.|Éteins la lumière et tais-toi.|Mach das Licht aus und sei leise.|불 끄고 조용히 해.
This car is too slow.|המכונית הזאת איטית מדי.|Este coche es muy lento.|Este carro é lento demais.|Cette voiture est trop lente.|Dieses Auto ist zu langsam.|이 차는 너무 느려.
Somebody killed the president.|מישהו הרג את הנשיא.|Alguien mató al presidente.|Alguém matou o presidente.|Quelqu'un a tué le président.|Jemand hat den Präsidenten getötet.|누군가 대통령을 죽였어.
I'll be back next week, I promise.|אני אחזור בשבוע הבא, אני מבטיח.|Volveré la próxima semana, lo prometo.|Volto na próxima semana, prometo.|Je reviens la semaine prochaine, promis.|Ich bin nächste Woche zurück, versprochen.|다음 주에 돌아올게, 약속해.
The children are playing in the forest.|הילדים משחקים ביער.|Los niños están jugando en el bosque.|As crianças estão brincando na floresta.|Les enfants jouent dans la forêt.|Die Kinder spielen im Wald.|아이들이 숲에서 놀고 있어.
What happened to your hand?|מה קרה ליד שלך?|¿Qué te pasó en la mano?|O que aconteceu com a sua mão?|Qu'est-ce qui est arrivé à ta main ?|Was ist mit deiner Hand passiert?|손이 왜 그래?
Everything will be different tomorrow.|הכול יהיה שונה מחר.|Todo será diferente mañana.|Tudo vai ser diferente amanhã.|Tout sera différent demain.|Morgen wird alles anders sein.|내일은 모든 게 달라질 거야.
""".trim().lines().map { it.split('|') }

internal object SubtitleTestData {
    val dictionary by lazy {
        SubtitleDictionary(listOf("assets/", "application/vlc-android/assets/").map { File(it + "subtitle_dictionary.txt") }.first { it.exists() }.reader())
    }

    /** The timing and the lines of a movie. Two movies with a different seed are unrelated */
    class Movie(seed: Int, count: Int = 700) {
        private val random = Random(seed)
        private val script = ArrayList<Triple<Long, Long, Int>>()

        init {
            var time = 20_000L
            repeat(count) {
                val length = random.nextLong(1000, 4500)
                script.add(Triple(time, time + length, random.nextInt(LINES.size)))
                time += length + if (random.nextInt(8) == 0) random.nextLong(5000, 40_000) else random.nextLong(80, 2500)
            }
        }

        /**
         * @param jitter maximum difference of the line times, as each translator has its own timing
         * @param missing part of the lines that are not translated
         */
        fun subtitle(language: String, jitter: Long = 0L, missing: Double = 0.0, seed: Int = 1): SubtitleTrack {
            val changes = Random(seed)
            return SubtitleTrack(script.filter { changes.nextDouble() >= missing }.map { (start, end, line) ->
                val shift = if (jitter == 0L) 0L else changes.nextLong(-jitter, jitter + 1)
                SubtitleCue(start + shift, end + shift, LINES[line][SubtitleDictionary.LANGUAGES.indexOf(language)])
            }, language)
        }
    }
}

internal fun SubtitleTrack.corrected(correction: TimeCorrection) = SubtitleTrack(correction.apply(cues), language)
